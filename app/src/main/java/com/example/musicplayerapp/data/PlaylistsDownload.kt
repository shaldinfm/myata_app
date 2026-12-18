package com.example.musicplayerapp.data

import java.io.IOException
import java.net.HttpURLConnection

/**
 * Reads the playlists file off an open connection, and refuses anything that is not it.
 *
 * The file is static text, so only a direct `200 text/plain` can be it. A site's HTML
 * page answered with 200 would otherwise parse to nothing or to nonsense, and a followed
 * redirect could quietly take the list from another domain.
 *
 * These rules are this one request's. The metadata and history requests go through
 * OkHttp and are not affected.
 */
internal object PlaylistsDownload {

    /** [lastModified] is 0 when the server sent none. */
    data class Document(val text: String, val lastModified: Long)

    /** Connects and reads. Throws [IOException] for any answer that is not the file. */
    fun read(connection: HttpURLConnection): Document {
        connection.instanceFollowRedirects = false

        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_OK) throw IOException("playlists: HTTP $status")

        val type = connection.contentType
        if (!isPlainText(type)) throw IOException("playlists: unexpected Content-Type $type")

        // The file is UTF-8 by contract, and the server does not say so in the header.
        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return Document(text, connection.lastModified)
    }

    private fun isPlainText(contentType: String?): Boolean =
        contentType?.substringBefore(';')?.trim().equals("text/plain", ignoreCase = true)
}
