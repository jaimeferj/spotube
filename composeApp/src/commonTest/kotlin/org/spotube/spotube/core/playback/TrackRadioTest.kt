/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.core.playback

import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrackAPI
import org.spotube.spotube.core.audioplayer.FakeMetadataTrackAPI
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakePluginService
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TrackRadioTest {
    /** The seed followed by 49 others, like Spotify's radio playlists. */
    private val playlist = (0 until 50).map { track("t$it") }
    private val radio = playlist.drop(1).map { it.id }

    private fun track(id: String) = MetadataTrack(
        id = id,
        title = "Track $id",
        durationMs = 200_000L,
        trackNumber = 1,
        discNumber = 1,
        artists = emptyList(),
        album = null,
        thumbnails = emptyList(),
        explicit = false,
        popularity = 50,
        isrcCode = null,
        externalUri = null
    )

    private fun trackRadio(recommend: (limit: Int) -> List<MetadataTrack>): TrackRadio {
        val api = object : MetadataTrackAPI by FakeMetadataTrackAPI() {
            override suspend fun recommendationsBasedOnTracks(seedTrackIds: List<String>, limit: Int): List<MetadataTrack> {
                assertEquals(listOf("t0"), seedTrackIds)
                return recommend(limit)
            }
        }
        return TrackRadio(FakePluginProvider(FakePluginService(api)))
    }

    private suspend fun TrackRadio.ids() = tracksFor(playlist.first()).map { it.id }

    @Test
    fun `returns the whole radio without the seed`() = runTest {
        assertEquals(radio, trackRadio { playlist.take(it) }.ids())
    }

    @Test
    fun `drops repeated tracks`() = runTest {
        assertEquals(radio, trackRadio { playlist + playlist }.ids())
    }

    @Test
    fun `gets the whole radio from a plugin that takes the limit as the offset`() = runTest {
        assertEquals(radio, trackRadio { playlist.drop(it).take(25) }.ids())
    }

    @Test
    fun `gets the whole radio when the plugin rejects an offset past the end`() = runTest {
        assertEquals(radio, trackRadio { offset ->
            check(offset < playlist.size) { "offset out of range" }
            playlist.drop(offset).take(25)
        }.ids())
    }

    @Test
    fun `is empty when there is no radio`() = runTest {
        assertEquals(emptyList(), trackRadio { emptyList() }.ids())
    }

    @Test
    fun `fails when the plugin keeps failing`() = runTest {
        assertFailsWith<IllegalArgumentException> { trackRadio { throw IllegalArgumentException("offline") }.ids() }
    }

    @Test
    fun `fails without a metadata plugin`() = runTest {
        assertFailsWith<IllegalStateException> { TrackRadio(FakePluginProvider()).ids() }
    }
}
