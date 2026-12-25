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

package org.spotube.spotube.core.remote

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrackAPI
import org.spotube.spotube.core.audioplayer.DeviceAudioPlayerQueue
import org.spotube.spotube.core.audioplayer.FakeAudioPlayer
import org.spotube.spotube.core.audioplayer.FakeAudioPlayerQueueRepository
import org.spotube.spotube.core.audioplayer.FakeBlacklistRepository
import org.spotube.spotube.core.audioplayer.FakeMetadataTrackAPI
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakePluginService
import org.spotube.spotube.core.audioplayer.FakeSettingsProvider
import org.spotube.spotube.core.jam.JamRoomClient
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.playback.CollectionPlaybackHelper
import org.spotube.spotube.core.playback.TrackRadio
import org.spotube.spotube.core.server.FakeAudioPluginService
import org.spotube.spotube.core.server.FakeAudioPluginSource
import org.spotube.spotube.core.server.FakeStreamingAudioPlayerQueue
import org.spotube.spotube.core.server.FakeTrackSourceRepository
import org.spotube.spotube.core.server.FakeUserSettingsSource
import org.spotube.spotube.core.server.StreamingUrlRepository
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Start radio" from the menu action down to what the player loads. */
class RequestRadioTest {
    private val player = FakeAudioPlayer()
    private lateinit var http: HttpClientFactory
    private lateinit var blacklist: FakeBlacklistRepository

    @BeforeTest
    fun setup() {
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        http = HttpClientFactory()
        blacklist = FakeBlacklistRepository()
    }

    @AfterTest
    fun teardown() {
        http.close()
        stopKoin()
    }

    private fun track(id: String) = MetadataTrack(
        id = id, title = "Track $id", durationMs = 200_000L, trackNumber = 1, discNumber = 1, artists = emptyList(),
        album = null, thumbnails = emptyList(), explicit = false, popularity = 50, isrcCode = null, externalUri = null)

    private val playlist = (0 until 50).map { track("t$it") }

    private fun controller(recommend: (limit: Int) -> List<MetadataTrack>): RemotePlaybackController {
        val plugins = FakePluginProvider(FakePluginService(object : MetadataTrackAPI by FakeMetadataTrackAPI() {
            override suspend fun recommendationsBasedOnTracks(seedTrackIds: List<String>, limit: Int) = recommend(limit)
        }))
        val queue = DeviceAudioPlayerQueue(player, FakeSettingsProvider(), FakeAudioPlayerQueueRepository(), plugins, blacklist)
        val audioPlugins = FakeAudioPluginSource(FakeAudioPluginService("audio"))
        val sources = FakeTrackSourceRepository()
        val settings = object : UserSettingsStore {
            override val userSettings = MutableStateFlow(UserSettings())
            override suspend fun updateSettings(newSettings: UserSettings) = Unit
        }
        val jam = JamRoomService(
            JamRoomClient(http), player, queue, settings, audioPlugins, sources,
            StreamingUrlRepository(audioPlugins, FakeStreamingAudioPlayerQueue(), sources, FakeUserSettingsSource()), {})
        return RemotePlaybackController(
            RemoteControlClient(http), unusedCollectionHelper(), queue, blacklist, jam, TrackRadio(plugins))
    }

    /** Its repositories need a whole PluginManager, and a radio never plays a collection. */
    private fun unusedCollectionHelper(): CollectionPlaybackHelper {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, CollectionPlaybackHelper::class.java) as CollectionPlaybackHelper
    }

    @Test
    fun `plays the seed followed by its whole radio with the published Spotify plugin`() = runBlocking {
        controller { offset -> playlist.drop(offset).take(25) }.requestRadio(playlist.first())

        withTimeout(10_000) { while (player.loadCallCount == 0) delay(10) }
        assertEquals(playlist.map { it.title }, player.lastLoadPlaylist?.map { it.title })
        assertEquals(0, player.lastLoadStartPosition)
        assertEquals(true, player.lastLoadAutoPlay)
    }

    @Test
    fun `keeps the queue and tells the user when there is no radio or it fails`() = runBlocking {
        for (recommend in listOf<(Int) -> List<MetadataTrack>>({ emptyList() }, { error("offline") })) {
            val controller = controller(recommend)
            val messages = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { controller.events.take(2).toList() }
            controller.requestRadio(playlist.first())
            val (starting, outcome) = withTimeout(10_000) { messages.await() }
            assertTrue("Track t0" in starting, starting)
            assertTrue(outcome.isNotBlank())
            assertEquals(0, player.loadCallCount)
        }
    }
}
