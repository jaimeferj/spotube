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

import co.touchlab.kermit.Logger
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.modules.plugin.PluginProvider
import kotlinx.coroutines.CancellationException

/** Finds the tracks of a song's radio through the selected metadata plugin. */
class TrackRadio(private val pluginProvider: PluginProvider) {
    private val logger = Logger.withTag("TrackRadio")

    /**
     * The radio of [seed], without [seed] itself; empty when the plugin has none.
     * Throws when no metadata plugin is selected or the plugin call fails.
     */
    suspend fun tracksFor(seed: MetadataTrack): List<MetadataTrack> {
        val plugin = checkNotNull(pluginProvider.selectedMetadataPlugin.value) { "No metadata plugin selected" }
        val tracks = plugin.use {
            val api = metadataTrackAPI
            val radio = try {
                api.recommendationsBasedOnTracks(listOf(seed.id), limit = RADIO_SIZE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Fetching the whole radio at once failed" }
                emptyList()
            }
            // The Spotify plugin (<= 1.2.0) passes the limit as the playlist offset and always returns one page
            // of 25, so asking for the whole radio lands past its end. Ask for its two pages instead.
            radio.ifEmpty {
                api.recommendationsBasedOnTracks(listOf(seed.id), limit = 0) +
                    api.recommendationsBasedOnTracks(listOf(seed.id), limit = RADIO_SIZE / 2)
            }
        }
        return tracks.filter { it.id != seed.id }.distinctBy { it.id }
    }

    companion object {
        /** Spotify's radio playlists have 50 tracks. */
        const val RADIO_SIZE = 50
    }
}
