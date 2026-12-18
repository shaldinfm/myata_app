package com.example.musicplayerapp

import android.security.NetworkSecurityPolicy
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.musicplayerapp.data.HistoryRepository
import com.example.musicplayerapp.data.HistoryResult
import com.example.musicplayerapp.data.MetadataRepository
import com.example.musicplayerapp.data.MyataHosts
import com.squareup.picasso.MemoryPolicy
import com.squareup.picasso.NetworkPolicy
import com.squareup.picasso.Picasso
import java.net.URI
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The station's real site, through the app's own network clients.
 *
 * The run that matters is Android 7.0 (API 24): its system store has no ISRG Root X1, so
 * there - and only there - these pass because `network_security_config.xml` says so. The
 * JVM half, `StreamTrustConfigTest`, checks the XML; this checks the handshake.
 *
 * Opt-in, because it needs the network and the live server. Read-only: it sends the GETs
 * the app sends on every start, and nothing to Last.fm or Supabase.
 *
 * ```
 * adb shell am instrument -w -e liveSite true -e class com.example.musicplayerapp.SiteLiveTest \
 *   dlinemedia.radioplayer.myata.test/com.example.musicplayerapp.MyataTestRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
class SiteLiveTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = SecureNetModule.getOkHttpClient(context)
    private val activeHost = URI(MyataHosts.METADATA_FEED).host

    @Test
    fun cleartextToTheSiteIsDenied() {
        val policy = NetworkSecurityPolicy.getInstance()
        for (host in listOf("radiomyata.com", "links.radiomyata.com", "radiomyata.ru")) {
            assertFalse(host, policy.isCleartextTrafficPermitted(host))
        }
    }

    @Test
    fun theMetadataFeedLoads() = live {
        val streams = MetadataRepository(client).pollMetadata().first()
        assertEquals(setOf("myata", "gold", "myata_hits"), streams.keys)
    }

    @Test
    fun theHistoryOfEveryStationLoads() = live {
        for (stream in listOf("myata", "gold", "myata_hits")) {
            val result = HistoryRepository(client).fetchHistory(stream, 30)
            assertTrue("$stream: $result", result is HistoryResult.Loaded)
            assertEquals(stream, 30, (result as HistoryResult.Loaded).tracks.size)
        }
    }

    @Test
    fun thePlaylistsAndTheirCoversLoad() = live {
        val playlists = MetadataRepository(client).fetchPlaylists()
        assertTrue("no playlists", playlists.isNotEmpty())
        assertEquals(setOf(activeHost), playlists.map { it.img.host }.toSet())
        for (playlist in listOf(playlists.first(), playlists.last())) {
            val cover = Picasso.get().load(playlist.img)
                .memoryPolicy(MemoryPolicy.NO_CACHE, MemoryPolicy.NO_STORE)
                .networkPolicy(NetworkPolicy.NO_CACHE, NetworkPolicy.NO_STORE)
                .resize(64, 64)
                .get()
            assertNotNull(playlist.img.toString(), cover)
        }
        Log.i("SiteLive", "host=$activeHost playlists=${playlists.size} first=${playlists.first().uri}")
    }

    private fun live(block: suspend () -> Unit) {
        assumeTrue(
            "live site tests are opt-in: -e liveSite true",
            InstrumentationRegistry.getArguments().getString("liveSite").toBoolean(),
        )
        runBlocking { withTimeout(60_000) { block() } }
    }
}
