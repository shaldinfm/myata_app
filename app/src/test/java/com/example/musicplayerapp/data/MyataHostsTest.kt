package com.example.musicplayerapp.data

import com.example.musicplayerapp.ui.AboutLinks
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which site the app talks to, address by address.
 *
 * Written out as literals rather than derived from [MyataHosts], so that changing the
 * domain - including a rollback - has to be done here on purpose as well.
 */
class MyataHostsTest {

    @Test
    fun `the app talks to the com site`() {
        assertSame(MyataHosts.COM, MyataHosts.ACTIVE)
        assertEquals("https://radiomyata.com/api_all_tracks.php", MyataHosts.METADATA_FEED)
        assertEquals("https://radiomyata.com/api_track_history.php", MyataHosts.TRACK_HISTORY)
        assertEquals("https://radiomyata.com/covers/playlists.com.txt", MyataHosts.PLAYLISTS_FEED)
        assertEquals("https://links.radiomyata.com/playlists/", MyataHosts.PLAYLISTS_PAGE)
        assertEquals(MyataHosts.PLAYLISTS_PAGE, AboutLinks.YANDEX_MUSIC)
        assertEquals("https://radiomyata.com/app/privacy.html", MyataHosts.PRIVACY_POLICY)
    }

    /** The domain and the file name move together: `.ru` has no `playlists.com.txt` contract. */
    @Test
    fun `the rollback site is exactly what earlier versions use`() {
        with(MyataHosts.RU) {
            assertEquals("https://radiomyata.ru/api_all_tracks.php", metadataFeed)
            assertEquals("https://radiomyata.ru/api_track_history.php", trackHistory)
            assertEquals("https://radiomyata.ru/covers/playlists.txt", playlistsFeed)
            assertEquals("https://links.radiomyata.ru/playlists/", playlistsPage)
        }
    }

    /**
     * No second copy of an address, and no `.ru` left behind.
     *
     * The metadata feed used to be spelled out in two places, and a migration that moved
     * one of them would have looked finished: the screen right, the notification and the
     * scrobbles still on the old domain.
     */
    @Test
    fun `nothing else in the code names either domain`() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val domain = Regex("""radiomyata\.(ru|com)""")
        val offenders = main.walkTopDown()
            .filter { it.extension in setOf("kt", "java") && it.name != "MyataHosts.kt" }
            .flatMap { file ->
                file.readLines()
                    .map { it.trim() }
                    .filterNot { it.startsWith("*") || it.startsWith("//") }
                    .filter { domain.containsMatchIn(it) }
                    .map { "${file.name}: $it" }
            }
            .toList()
        assertTrue("addresses outside MyataHosts: $offenders", offenders.isEmpty())
    }
}
