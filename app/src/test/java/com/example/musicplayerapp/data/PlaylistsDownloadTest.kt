package com.example.musicplayerapp.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What counts as the playlists file, against a real socket.
 *
 * The server is a few lines over [ServerSocket] so the responses can be exactly the ones
 * in question, and so a redirect that *was* followed would show up as a second request.
 */
class PlaylistsDownloadTest {

    private val line = "https://radiomyata.com/covers/a.png — https://links.radiomyata.com/playlists/?slug=a"
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val requested = CopyOnWriteArrayList<String>()

    @After
    fun stop() = server.close()

    /** The header the server really sends: no charset. The dash must survive that. */
    @Test
    fun `plain text without a charset is read as UTF-8`() {
        serve("200 OK", "text/plain", line, "Last-Modified: Fri, 18 Dec 2026 03:48:11 GMT")

        val document = PlaylistsDownload.read(connect())

        assertEquals(line, document.text)
        assertEquals(1_797_565_691_000L, document.lastModified)
        assertEquals(1, PlaylistFeed.parse(document.text).size)
    }

    @Test
    fun `a charset and letter case in the type do not matter`() {
        serve("200 OK", "Text/Plain; charset=utf-8", line)
        assertEquals(line, PlaylistsDownload.read(connect()).text)
    }

    @Test
    fun `no Last-Modified is reported as zero`() {
        serve("200 OK", "text/plain", line)
        assertEquals(0L, PlaylistsDownload.read(connect()).lastModified)
    }

    @Test
    fun `an HTML page answered with 200 is refused`() {
        serve("200 OK", "text/html; charset=utf-8", "<html></html>")
        assertRefused("text/html")
    }

    @Test
    fun `an answer without a type is refused`() {
        serve("200 OK", null, line)
        assertRefused("Content-Type")
    }

    @Test
    fun `an error status is refused even as plain text`() {
        serve("404 Not Found", "text/plain", line)
        assertRefused("404")
    }

    @Test
    fun `another success status is refused`() {
        serve("206 Partial Content", "text/plain", line)
        assertRefused("206")
    }

    @Test
    fun `a redirect is refused and not followed`() {
        for (status in listOf("301 Moved Permanently", "302 Found", "307 Temporary Redirect")) {
            requested.clear()
            serve(status, "text/plain", line, "Location: http://127.0.0.1:${server.localPort}/elsewhere")
            assertRefused(status.take(3))
            assertEquals(listOf("/playlists"), requested.toList())
        }
    }

    /** Nothing to show; the caller treats an empty list as a failed load, as it always has. */
    @Test
    fun `an empty file parses to no playlists`() {
        serve("200 OK", "text/plain", "")
        assertTrue(PlaylistFeed.parse(PlaylistsDownload.read(connect()).text).isEmpty())
    }

    private fun assertRefused(reason: String) {
        val error = assertThrows(IOException::class.java) { PlaylistsDownload.read(connect()) }
        assertTrue("${error.message}", reason in error.message.orEmpty())
    }

    private fun connect(): HttpURLConnection =
        (URL("http://127.0.0.1:${server.localPort}/playlists").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
        }

    /** Answers the next connection, and only that one, with this response. */
    private fun serve(status: String, type: String?, body: String, vararg headers: String) {
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    requested += reader.readLine().split(' ')[1]
                    while (reader.readLine().orEmpty().isNotEmpty()) Unit
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val head = buildString {
                        append("HTTP/1.1 $status\r\n")
                        if (type != null) append("Content-Type: $type\r\n")
                        headers.forEach { append("$it\r\n") }
                        append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                    }
                    socket.getOutputStream().apply {
                        write(head.toByteArray(Charsets.ISO_8859_1))
                        write(bytes)
                        flush()
                    }
                }
            } catch (e: SocketException) {
                // The server was closed at the end of the test.
            }
        }
    }
}
