#!/usr/bin/env bash
# Builds an installable APK of a pull request in this fork and publishes it as a prerelease.
#
#   test-apk/build.sh            build the current head of the PR branch
#   test-apk/build.sh <commit>   build that commit (it must be pushed to the fork)
#   DRY_RUN=1 test-apk/build.sh  build, sign and check, but publish nothing
#
# GitHub Actions compiles it (.github/workflows/test-apk.yml). The signing key stays on this computer.
set -euo pipefail

REPO=jaimeferj/spotube
PR_URL=https://github.com/team-spotube/spotube/pull/3375
PR_BRANCH=feat/track-radio
BUILD_BRANCH=build/start-radio-apk
TAG=start-radio-test
ASSET=Spotube-start-radio.apk
PACKAGE=org.spotube.spotube.nightly
CERT_SHA256=b16e88e2a81f6f1b92a6719aa5c514a141d4b4cf525f3a59ccff48c1bb14c074

KEY_DIR=${KEY_DIR:-$HOME/.local/share/spotube-radio}
TOOLS=${TOOLS:-$HOME/.cache/spotube-radio}
export JAVA_HOME=${JAVA_HOME:-$TOOLS/jdk}
BUILD_TOOLS=$(ls -d "${ANDROID_HOME:-$TOOLS/sdk}"/build-tools/* | sort -V | tail -1)
URL=https://github.com/$REPO/releases/download/$TAG/$ASSET

die() { echo "error: $*" >&2; exit 1; }
prop() { sed -n "s/^$1=//p" "$KEY_DIR/signing.properties"; }

cd "$(git rev-parse --show-toplevel)"
[ "$(git branch --show-current)" = "$BUILD_BRANCH" ] || die "switch to $BUILD_BRANCH first"
[ -r "$KEY_DIR/release.jks" ] || die "no signing key in $KEY_DIR"

commit=${1:-$(git ls-remote origin "refs/heads/$PR_BRANCH" | cut -f1)}
[[ $commit =~ ^[0-9a-f]{40}$ ]] || die "not a full commit SHA: '$commit'"
subject=$(gh api "repos/$REPO/commits/$commit" --jq '.commit.message | split("\n")[0]')
echo "Building $commit ($subject)"

echo "$commit" > test-apk/commit
if [ -n "$(git status --porcelain -- test-apk/commit)" ]; then
    git add test-apk/commit
    git commit -q -m "build: test APK of ${commit:0:8}" -- test-apk/commit
else
    echo "This commit was already requested; using its latest run"
fi
head=$(git rev-parse HEAD)
git push -q origin "HEAD:refs/heads/$BUILD_BRANCH"

run=
for _ in $(seq 24); do
    run=$(gh run list -R "$REPO" --branch "$BUILD_BRANCH" --commit "$head" --limit 1 --json databaseId --jq '.[0].databaseId // empty')
    [ -n "$run" ] && break
    sleep 5
done
[ -n "$run" ] || die "no workflow run started; check https://github.com/$REPO/actions"
echo "Run: https://github.com/$REPO/actions/runs/$run"
until [ "$(gh run view "$run" -R "$REPO" --json status --jq .status || true)" = completed ]; do sleep 20; done
[ "$(gh run view "$run" -R "$REPO" --json conclusion --jq .conclusion)" = success ] || die "the build failed"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
gh run download "$run" -R "$REPO" -n test-apk -D "$work/artifact"
[ "$(cat "$work/artifact/commit")" = "$commit" ] || die "the artifact is from another commit"
code=$(cat "$work/artifact/version-code")
[[ $code =~ ^[0-9]+$ ]] || die "bad version code"

apk=$work/$ASSET
KS_PASS=$(prop release.signing.storePassword) KEY_PASS=$(prop release.signing.keyPassword) \
    "$BUILD_TOOLS/apksigner" sign --ks "$KEY_DIR/release.jks" --ks-key-alias "$(prop release.signing.keyAlias)" \
    --ks-pass env:KS_PASS --key-pass env:KEY_PASS --out "$apk" "$work/artifact/unsigned.apk" 2> "$work/sign.log" ||
    { grep -v '^WARNING' "$work/sign.log" >&2; die "signing failed"; }

check() {
    local certs badging
    certs=$("$BUILD_TOOLS/apksigner" verify --print-certs "$1" 2>/dev/null) || die "the signature doesn't verify"
    grep -q "SHA-256 digest: $CERT_SHA256" <<< "$certs" || die "signed with another key"
    badging=$("$BUILD_TOOLS/aapt2" dump badging "$1")
    grep -q "^package: name='$PACKAGE' versionCode='$code' " <<< "$badging" || die "unexpected package or version"
    for abi in arm64-v8a armeabi-v7a x86_64; do
        unzip -l "$1" "lib/$abi/libcompose_app.so" > /dev/null || die "the Rust library is missing for $abi"
    done
}
check "$apk"
sha=$(sha256sum "$apk" | cut -d' ' -f1)
if [ "${DRY_RUN:-0}" = 1 ]; then
    echo "Dry run: commit $commit, version code $code, sha256 $sha"
    exit 0
fi

cat > "$work/notes.md" <<NOTES
**Personal test build, not an official Spotube release.** Made from [team-spotube/spotube#3375]($PR_URL) to try it on a phone. For the real app, go to [spotube.org](https://spotube.org).

- Commit: [\`${commit:0:8}\`](https://github.com/$REPO/commit/$commit) ($subject)
- App: \`$PACKAGE\` ("Spotube Nightly"), version code $code
- SHA-256: \`$sha\`

It installs next to the normal Spotube app. If the official Spotube Nightly is installed, Android refuses this one until that is removed, because they are signed with different keys.
NOTES

git push -q -f origin "$commit:refs/tags/$TAG"
title="Start radio test build $code"
if gh release view "$TAG" -R "$REPO" > /dev/null 2>&1; then
    gh release upload "$TAG" "$apk" -R "$REPO" --clobber
    gh release edit "$TAG" -R "$REPO" --title "$title" --notes-file "$work/notes.md" --prerelease --latest=false > /dev/null
else
    gh release create "$TAG" "$apk" -R "$REPO" --verify-tag --title "$title" --notes-file "$work/notes.md" --prerelease --latest=false > /dev/null
fi

# Check what a phone without a GitHub login gets
curl -fsSL --retry 5 --retry-all-errors -o "$work/published.apk" "$URL"
[ "$(sha256sum "$work/published.apk" | cut -d' ' -f1)" = "$sha" ] || die "the published file differs from the signed one (cached?)"
check "$work/published.apk"
echo "Published: $URL"
echo "commit $commit, version code $code, sha256 $sha"
