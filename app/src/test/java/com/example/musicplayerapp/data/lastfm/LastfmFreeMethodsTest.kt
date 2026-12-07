package com.example.musicplayerapp.data.lastfm

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app reaches Last.fm only through methods that stay free without Last.fm Pro.
 *
 * Since 1 December 2026 every other method needs Pro on the account that owns the
 * api key, and answers error 33 without it. The free set is the scrobbling one:
 * https://support.last.fm/t/api-update-pro-will-not-be-required-to-use-scrobbling-methods/121188
 *
 * [LastfmRequestFactory] is the only thing that builds a [LastfmRequest] in
 * `src/main`, so pinning what it can build pins what the app can send. A new
 * builder - a paid method creeping back in, as `user.getInfo` once did for the
 * card's lifetime count - fails here until somebody decides it in writing.
 */
class LastfmFreeMethodsTest {

    private val factory = LastfmRequestFactory(
        "0123456789abcdef0123456789abcdef",
        SharedSecretSigner("fedcba9876543210fedcba9876543210"),
    )

    @Test
    fun `every request the factory can build is a free method`() {
        val built = listOfNotNull(
            factory.authGetToken(),
            factory.authGetSession("tok-fake"),
            factory.updateNowPlaying(artist = "a", track = "t", sessionKey = "sk-fake", durationSec = 200),
            factory.scrobble(listOf(LastfmScrobble("a", "t", 1_789_000_000L, durationSec = 200)), "sk-fake"),
        )
        assertEquals("every builder produced a request", 4, built.size)
        for (request in built) {
            assertTrue("${request.method} needs Last.fm Pro", request.method in FREE_WITHOUT_PRO)
            assertEquals("the method parameter agrees", request.method, request.params["method"])
        }
    }

    @Test
    fun `the factory has exactly these four builders`() {
        // Every public instance method that returns a request, by name. Adding one
        // means adding it to the test above, against the free set.
        val builders = LastfmRequestFactory::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            .filter { it.returnType == LastfmRequest::class.java }
            .map { it.name }
            .toSet()
        assertEquals(setOf("authGetToken", "authGetSession", "updateNowPlaying", "scrobble"), builders)
    }

    private companion object {
        /** Last.fm's list, verbatim. The app uses the first four. */
        val FREE_WITHOUT_PRO = setOf(
            "auth.getToken",
            "auth.getSession",
            "track.updateNowPlaying",
            "track.scrobble",
            "track.removeNowPlaying",
            "auth.getMobileSession",
        )
    }
}
