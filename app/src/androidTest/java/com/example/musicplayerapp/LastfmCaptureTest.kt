package com.example.musicplayerapp

import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.musicplayerapp.data.ThemeStore
import com.example.musicplayerapp.data.lastfm.LastfmApi
import com.example.musicplayerapp.data.lastfm.LastfmBackend
import com.example.musicplayerapp.data.lastfm.LastfmConfig
import com.example.musicplayerapp.data.lastfm.LastfmRequest
import com.example.musicplayerapp.data.lastfm.LastfmStoredSession
import com.example.musicplayerapp.data.lastfm.LastfmTransportResult
import com.example.musicplayerapp.data.lastfm.PrefsLastfmSessionStore
import com.example.musicplayerapp.ui.settings.ThemeMode
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Screenshots of settings-lastfm for the owner's review: the disconnected and the
 * connected card, light and dark.
 *
 * Opt-in, like the other capture tests, because the connected card needs a linked
 * account and the only safe way to have one is a fabricated session over a
 * recording transport that answers nothing - no request reaches Last.fm, and the
 * test fails if the screen asked for anything at all.
 *
 * ```
 * ./gradlew connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.captureLastfm=true \
 *   "-Pandroid.testInstrumentationRunnerArguments.class=com.example.musicplayerapp.LastfmCaptureTest"
 * ```
 *
 * Writes `lastfm-{disconnected,connected}-{light,dark}.png` to `/sdcard/Pictures`.
 */
@RunWith(AndroidJUnit4::class)
class LastfmCaptureTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = PrefsLastfmSessionStore(context)
    private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val SHARED = "/sdcard/Pictures"

    @Before
    fun open() {
        assumeTrue(
            "opt in with -Pandroid.testInstrumentationRunnerArguments.captureLastfm=true",
            InstrumentationRegistry.getArguments().getString("captureLastfm")
                ?.trim().equals("true", ignoreCase = true),
        )
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.executeShellCommand(
                "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS"
            ).close()
        }
        LastfmConfig.configuredOverrideForTest = true
        LastfmBackend.overrideForInstrumentation {
            object : LastfmApi {
                override suspend fun send(request: LastfmRequest): LastfmTransportResult {
                    calls += request.method
                    return LastfmTransportResult.Unreachable("Capture")
                }
            }
        }
        LastfmBackend.overrideRequestsForInstrumentation { LiveLastfm.fakeRequests() }
    }

    @After
    fun close() {
        LiveLastfm.restoreOffline()
        LastfmConfig.configuredOverrideForTest = null
        store.write(LastfmStoredSession.EMPTY)
        ThemeStore.clearForTest(context)
    }

    @Test
    fun capturesBothCardsInBothThemes() {
        for ((mode, theme) in listOf(ThemeMode.LIGHT to "light", ThemeMode.DARK to "dark")) {
            ThemeStore.write(context, mode)
            for ((session, card) in listOf(
                LastfmStoredSession.EMPTY to "disconnected",
                LastfmStoredSession(sessionKey = "sk-capture", username = "f0ul482") to "connected",
            )) {
                store.write(session)
                withMainActivity {
                    openSettingsAndSettle()
                    on { it.findViewById<View>(R.id.settings_row_lastfm).performClick() }
                    val heading = context.getString(
                        if (card == "connected") R.string.lastfm_card_connected_heading
                        else R.string.lastfm_card_disconnected_heading
                    )
                    await("the $card card") {
                        it.currentDestinationIdOrNull() == R.id.settings_lastfm &&
                            it.findViewById<TextView>(R.id.lastfm_card_heading).text.toString() == heading
                    }
                    settle()
                    screencap("$SHARED/lastfm-$card-$theme.png")
                }
            }
        }
        assertEquals("the screen asked Last.fm for nothing", emptyList<String>(), calls.toList())
        android.util.Log.i("LastfmQA", "screenshots written to $SHARED")
    }

    /** Past the navigation and the theme's first frame, so the shot is the resting one. */
    private fun settle() {
        instrumentation.runOnMainSync { }
        Thread.sleep(800)
    }

    private fun screencap(path: String) {
        instrumentation.uiAutomation
            .executeShellCommand("screencap -p $path")
            .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it) }
            .use { it.readBytes() }
    }

    private fun await(what: String, timeoutMs: Long = 15_000, check: (MainActivity) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var ok = false
            runCatching { on { ok = check(it) } }
            if (ok) return
            Thread.sleep(25)
        }
        error("timed out waiting for $what")
    }

    private fun on(block: (MainActivity) -> Unit) {
        instrumentation.runOnMainSync { block(resumedMainActivity()) }
    }
}
