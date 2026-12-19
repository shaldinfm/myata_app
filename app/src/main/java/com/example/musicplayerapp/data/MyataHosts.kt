package com.example.musicplayerapp.data

/**
 * The station's own web addresses - the only place in the app that names them.
 *
 * The site moved from `radiomyata.ru` to `radiomyata.com`. Both answer, from the same
 * backend, and have to: every version released before this one only knows `.ru`.
 *
 * A [Site] is a domain *and* its playlists file, because the two differ together:
 * `.ru/covers/playlists.txt` lists `.ru` covers and links for the old versions, and
 * `.com/covers/playlists.com.txt` lists the same playlists with `.com` ones.
 *
 * ## Rolling back
 *
 * Point [ACTIVE] at [RU] and ship a hotfix. That is the whole procedure, and it is a
 * release, not a runtime decision: nothing in the app falls back from one domain to the
 * other on its own. `network_security_config.xml` keeps its `.ru` block so such a build
 * still works on Android 7.0.
 *
 * XML cannot read these constants, so `StreamTrustConfigTest` checks that the config
 * covers the hosts named here.
 */
object MyataHosts {

    internal data class Site(
        val origin: String,
        val linksOrigin: String,
        val playlistsFile: String,
    ) {
        val metadataFeed = "$origin/api_all_tracks.php"
        val trackHistory = "$origin/api_track_history.php"
        val playlistsFeed = "$origin/covers/$playlistsFile"
        val playlistsPage = "$linksOrigin/playlists/"
        val privacyPolicy = "$origin/app/privacy.html"
    }

    internal val COM = Site(
        origin = "https://radiomyata.com",
        linksOrigin = "https://links.radiomyata.com",
        playlistsFile = "playlists.com.txt",
    )

    /** Rollback only. See the class comment. */
    internal val RU = Site(
        origin = "https://radiomyata.ru",
        linksOrigin = "https://links.radiomyata.ru",
        playlistsFile = "playlists.txt",
    )

    internal val ACTIVE = COM

    /** What is on air on every station, with its timing. */
    val METADATA_FEED: String = ACTIVE.metadataFeed

    /** Past tracks of one station; takes `stream` and `limit`. */
    val TRACK_HISTORY: String = ACTIVE.trackHistory

    /** HOME's playlists: cover and link of each. Read by [PlaylistsDownload]. */
    val PLAYLISTS_FEED: String = ACTIVE.playlistsFeed

    /** The playlists page the Я.Музыка tile opens in a browser. */
    val PLAYLISTS_PAGE: String = ACTIVE.playlistsPage

    /** The privacy policy, opened in a browser. Same file on both domains. */
    val PRIVACY_POLICY: String = ACTIVE.privacyPolicy
}
