package com.example.musicplayerapp

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.musicplayerapp.data.PlaybackIntentStore
import com.example.musicplayerapp.data.SleepTimerStore
import com.example.musicplayerapp.data.Streams
import com.example.musicplayerapp.service.MediaPlayerService
import com.example.musicplayerapp.service.PlaybackIntentContract
import com.example.musicplayerapp.service.PlaybackLog
import com.example.musicplayerapp.service.SleepTimerContract
import com.example.musicplayerapp.utils.ServiceUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * S1: a Stop from the session ends the listener's intent and every armed attempt.
 *
 * ## The defect
 *
 * `ForwardingPlayer.stop()` - `MediaController.stop()` (COMMAND_STOP), the media key
 * STOP, a legacy controller's `onStop` (Bluetooth/AVRCP, Android Auto) and swiping
 * the media notification away - stopped the ExoPlayer and nothing else.
 * `userWantsPlayback`, the durable record and the armed retry survived it: the retry
 * fired and the radio came back by itself; a parked episode was woken by the
 * returning network; a restore of the saved intent read "playback wanted".
 *
 * ## How a failure is made without the internet or Dline
 *
 * The app's own uid is cut off with `iptables` (the emulator image is `google_apis`,
 * so `su` is available to the shell): every stream connection is refused at once,
 * Media3 reports a network error, and `RecoveryPolicy` arms its retries exactly as on
 * a real outage. Nothing in this class reaches a stream server, before or after the
 * fix - a regression that restarts playback shows itself as a retry and a
 * `BUFFERING` in the log and the player, not as audio.
 *
 * ## The test's own iptables rules, and nobody else's
 *
 * Everything this class adds lives in one chain of its own, [TEST_CHAIN], in both
 * `iptables` and `ip6tables`: the chain holds the REJECT/DROP, and `OUTPUT` holds one
 * jump into it for the app's uid. Cleanup ([removeTestNetworkRules]) deletes exactly
 * the `OUTPUT` rules that jump into [TEST_CHAIN], then flushes and deletes the chain -
 * nothing else is matched, so rules from anyone else (netd, another suite, a person
 * at the shell) are never touched, even one for the same uid. It runs before every
 * test (a crashed or killed earlier run leaves nothing behind for this one) and after
 * every test, and each pass checks that no trace of [TEST_CHAIN] is left and writes
 * one `S1Net` log line with what it removed.
 *
 * ## Without root
 *
 * On an image without `su` (`google_play`, a real phone) every test is **skipped**,
 * not failed and not passed: JUnit reports it as an assumption failure, and the
 * [skipLog] rule writes one `S1Result SKIPPED <test>: <reason>` line per test so a
 * run can be counted - `adb logcat -s S1Result` - and a skip is never mistaken for a
 * pass. Beyond the one `su 0 id` probe nothing is run against the device then: no
 * iptables, no player, no controller. `-e s1NoRoot true` makes a rooted image behave
 * as an unrooted one (without even the probe), to check exactly that. s05 and s10 are
 * skipped the same way below API 30, with the same `SKIPPED` line.
 *
 * Note that `am instrument` still ends such a run with `OK (n tests)`: skips are
 * status `-4` per test and the `SKIPPED` lines, never the summary.
 *
 * ## The witnesses
 *
 * The player as the session sees it (state, `isPlaying`), the durable record, and
 * the service's own `MyataPlayback` log: `RECOVERY_ATTEMPT` is the one line every
 * retry writes as it fires, `RECOVERY_RESUMED_ON_NETWORK` the one a parked episode
 * writes as the network wakes it.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackStopIntentServiceTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    private lateinit var scenario: ActivityScenario<MainActivity>
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var originalMusicVolume = -1
    private var airplane = false

    /** Set once [setUp] is past the root check; [tidy] touches nothing before that. */
    private var rooted = false

    /** One `S1Result SKIPPED` line per skipped test, so a run can count its skips. */
    @get:Rule
    val skipLog = object : TestWatcher() {
        override fun skipped(e: AssumptionViolatedException, description: Description) {
            android.util.Log.w("S1Result", "SKIPPED ${description.methodName}: ${e.message}")
        }
    }

    @Before
    fun setUp() {
        val simulated = InstrumentationRegistry.getArguments().getString("s1NoRoot") == "true"
        val id = if (simulated) "simulated by -e s1NoRoot true" else shell("su 0 id").trim()
        assumeTrue("no root shell (needs a google_apis emulator): $id", !simulated && id.contains("uid=0"))
        rooted = true
        muteMusicStream()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitController()
        awaitStoppedAndEmpty("setUp baseline")
        PlaybackIntentStore.clearForTest(context)
        SleepTimerStore.clearForTest(context)
        drainService()
        shell("logcat -c")
        removeTestNetworkRules("before") // after the clear, so its S1Net line stays in the log
    }

    @After
    fun tidy() {
        if (!rooted) return // skipped: nothing was started, nothing to undo
        if (airplane) setAirplane(false)
        runCatching { awaitStoppedAndEmpty("tearDown") }
        val cleanup = runCatching { removeTestNetworkRules("after") }
        releaseController()
        PlaybackIntentStore.clearForTest(context)
        SleepTimerStore.clearForTest(context)
        restoreMusicVolume()
        if (this::scenario.isInitialized) scenario.close()
        cleanup.getOrThrow() // a rule left behind fails this test, after the rest is undone
    }

    // ==================== Stop with a fast retry armed ====================

    @Test
    fun s01_controller_stop_cancels_an_armed_fast_retry() =
        stopWithFastRetryArmed("s01") { onPlayer { it.stop() } }

    @Test
    fun s02_media_key_stop_cancels_an_armed_fast_retry() =
        stopWithFastRetryArmed("s02") { legacyStop(mediaKey = true) }

    @Test
    fun s03_legacy_transport_stop_cancels_an_armed_fast_retry() =
        stopWithFastRetryArmed("s03") { legacyStop(mediaKey = false) }

    private fun stopWithFastRetryArmed(name: String, stop: () -> Unit) {
        blockNetwork()
        play(Streams.MYATA)
        // The second retry waits 2 s (+ up to 250 ms): a window the Stop lands in.
        awaitLog("$name: the second fast retry armed") { "RECOVERY_SCHEDULED" in it && "attempt=2 " in it }
        val stopAt = logMark()
        stop()
        val after = awaitLog("$name: the Stop arrived") { "PLAYER_STOP" in it && "source=session" in it }
        assertStopEndedEverything(name, stopAt, expectCancelledPhase = "fast")
        assertQuiet(name, stopAt, QUIET_AFTER_FAST_MS)
        result("$name stop=${field(after, "state")}")
    }

    // ==================== Stop with the slow retry armed ====================

    /** The fast budget spent (1+2+4+8+16+30 s), one attempt armed five minutes out. */
    @Test
    fun s04_stop_cancels_the_armed_slow_retry() {
        blockNetwork()
        play(Streams.GOLD)
        awaitLog("s04: the fast budget spent", timeoutMs = 120_000) { "RECOVERY_GAVE_UP" in it }
        assertTrue(lastLog { "RECOVERY_SCHEDULED" in it }!!.contains("phase=slow"))
        val stopAt = logMark()
        onPlayer { it.stop() }
        assertStopEndedEverything("s04", stopAt, expectCancelledPhase = "slow")
        assertQuiet("s04", stopAt, 10_000)
    }

    // ==================== Stop while parked, then the network returns ====================

    @Test
    fun s05_stop_while_waiting_for_the_network_then_the_network_returns() {
        assumeTrue("airplane mode by `cmd connectivity` needs API 30+", Build.VERSION.SDK_INT >= 30)
        blockNetwork() // even a regression that restarts on the network reaches no server
        setAirplane(true)
        awaitNoNetwork()
        play(Streams.XTRA)
        awaitLog("s05: the episode parked") { "RECOVERY_WAITING_FOR_NETWORK" in it }
        val stopAt = logMark()
        onPlayer { it.stop() }
        awaitStored("s05: the record") { it is PlaybackIntentStore.Stored.Known && !it.wantsPlayback }
        setAirplane(false)
        awaitLog("s05: the network is back", timeoutMs = 30_000, since = stopAt) { "NETWORK_AVAILABLE" in it }
        assertQuiet("s05", stopAt, 10_000)
        assertFalse("the network woke an episode the listener had stopped",
            logsSince(stopAt).any { "RECOVERY_RESUMED_ON_NETWORK" in it })
    }

    // ==================== Stop, then the saved intent is restored ====================

    /**
     * What Stop leaves in the durable record, and that restoring the saved intent
     * does not undo it.
     *
     * This is **not** a process death. The service and the test share one process,
     * so killing it would kill the test, and `START_STICKY` comes back with a null
     * intent no test can send. Instead [PlaybackIntentContract.ACTION_RESTORE] (debug
     * builds only) runs, on the live service, the same restore method a null-intent
     * restart runs; the record it reads is the real one on disk. What is not covered
     * here: the process actually dying, the system re-creating the service, and
     * anything kept only in memory surviving or not - the record is written to
     * storage, so the restore does not depend on memory.
     */
    @Test
    fun s06_stop_is_not_undone_by_restoring_the_saved_intent() {
        blockNetwork()
        play(Streams.MYATA)
        awaitLog("s06: a retry armed") { "RECOVERY_SCHEDULED" in it }
        val stopAt = logMark()
        onPlayer { it.stop() }
        // What the restore reads. Before S1 this said "wanted".
        assertEquals(
            PlaybackIntentStore.Stored.Known(Streams.MYATA, wantsPlayback = false),
            awaitStored("s06: the record") { it is PlaybackIntentStore.Stored.Known && !it.wantsPlayback },
        )
        command(PlaybackIntentContract.ACTION_RESTORE)
        drainService()
        assertQuiet("s06", stopAt, 5_000)
        assertFalse("restoring the saved intent resumed playback after Stop",
            logsSince(stopAt).any { "PLAYBACK_INTENT_RESUMING" in it })
    }

    // ==================== Stop on a connection that hangs ====================

    /**
     * Before READY, on a connection that never answers (DROP, not REJECT): nothing
     * that was in flight at the Stop - the load, its 30 s connect timeout, a late
     * error - may start anything afterwards.
     */
    @Test
    fun s07_stop_before_ready_on_a_hanging_connection() {
        blockNetwork(target = "DROP")
        play(Streams.GOLD)
        awaitPlayerState(Player.STATE_BUFFERING)
        Thread.sleep(1_000)
        val stopAt = logMark()
        onPlayer { it.stop() }
        assertStopEndedEverything("s07", stopAt, expectCancelledPhase = null)
        assertQuiet("s07", stopAt, 40_000) // past the stream client's 30 s connect timeout
        assertFalse("a late error armed a retry after Stop",
            logsSince(stopAt).any { "RECOVERY_SCHEDULED" in it })
    }

    // ==================== Play after Stop ====================

    @Test
    fun s08_play_after_stop_starts_a_fresh_episode() {
        blockNetwork()
        play(Streams.MYATA)
        awaitLog("s08: a retry armed") { "RECOVERY_SCHEDULED" in it }
        onPlayer { it.stop() }
        awaitStored("s08: stopped") { it is PlaybackIntentStore.Stored.Known && !it.wantsPlayback }
        Thread.sleep(3_000)

        val playAt = logMark()
        onPlayer { it.play() }
        assertEquals(
            "Play after Stop is the listener's intent again",
            PlaybackIntentStore.Stored.Known(Streams.MYATA, wantsPlayback = true),
            awaitStored("s08: wanted again") { it is PlaybackIntentStore.Stored.Known && it.wantsPlayback },
        )
        // The connection is still refused, so the proof that the episode is live is the
        // recovery machinery working again from a fresh budget.
        val armed = awaitLog("s08: recovery is live again", since = playAt) { "RECOVERY_SCHEDULED" in it }
        assertEquals("a fresh budget", "1", field(armed, "attempt"))
        // From IDLE, Media3's session prepares the player itself before it hands the
        // controller's play() on, so ForwardingPlayer.play() already sees BUFFERING.
        val after = logsSince(playAt)
        assertTrue("the session's Play reached the player", after.any { "PLAYER_PLAY" in it && "source=session" in it })
        assertTrue("the player left IDLE again", after.any { "STATE_CHANGED" in it && "state=BUFFERING" in it })
    }

    // ==================== Swiping the notification away ====================

    /**
     * Swiping the media notification away while a fast retry is armed ends the
     * intent and cancels the retry, like any other Stop.
     *
     * The system fires the notification's `deleteIntent` when it is swiped away; the
     * test fires the very same `PendingIntent`, taken from the notification the
     * service posted, rather than dragging the shade (a gesture that is slow and
     * flaky on emulators). In Media3 1.7.1 that intent is a media-button STOP from
     * the notification's own controller, flagged `NOTIFICATION_DISMISSED_EVENT_KEY`,
     * so it reaches the player through the same `ForwardingPlayer.stop()` as s01-s03 -
     * if a Media3 update routes it elsewhere, this is the test that says so.
     *
     * On API 31 the notification was still ongoing (not swipeable) at this moment, in
     * s09 and in s10 alike: the service was still in the foreground. A listener can
     * swipe it once the service has left the foreground, which these tests do not wait
     * for; what they pin is where the delete intent leads, whenever it is fired. Each
     * writes the flag it saw as `notificationOngoingAtSwipe` in its `S1Result` line.
     */
    @Test
    fun s09_swiping_the_notification_away_cancels_an_armed_fast_retry() {
        blockNetwork()
        play(Streams.MYATA)
        val notification = awaitMediaNotification("s09")
        awaitLog("s09: the second fast retry armed") { "RECOVERY_SCHEDULED" in it && "attempt=2 " in it }
        val ongoing = mediaNotificationOrNull()?.let { (it.flags and Notification.FLAG_ONGOING_EVENT) != 0 }
        val stopAt = logMark()
        notification.deleteIntent.send()
        val after = awaitLog("s09: the swipe arrived as a Stop", since = stopAt) {
            "PLAYER_STOP" in it && "source=session" in it
        }
        assertStopEndedEverything("s09", stopAt, expectCancelledPhase = "fast")
        assertQuiet("s09", stopAt, QUIET_AFTER_FAST_MS)
        result("s09 stop=${field(after, "state")} notificationOngoingAtSwipe=$ongoing")
    }

    /**
     * The same swipe while the episode is parked waiting for the network: the
     * intent ends, and the returning network wakes nothing.
     */
    @Test
    fun s10_swiping_the_notification_away_while_waiting_for_the_network() {
        assumeTrue("airplane mode by `cmd connectivity` needs API 30+", Build.VERSION.SDK_INT >= 30)
        blockNetwork() // even a regression that restarts on the network reaches no server
        setAirplane(true)
        awaitNoNetwork()
        play(Streams.GOLD)
        awaitLog("s10: the episode parked") { "RECOVERY_WAITING_FOR_NETWORK" in it }
        val notification = awaitMediaNotification("s10")
        val ongoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val stopAt = logMark()
        notification.deleteIntent.send()
        awaitLog("s10: the swipe arrived as a Stop", since = stopAt) { "PLAYER_STOP" in it && "source=session" in it }
        awaitLog("s10: the intent was cleared", since = stopAt) { "USER_INTENT_CLEARED" in it && "reason=user_stop" in it }
        awaitStored("s10: the record") { it is PlaybackIntentStore.Stored.Known && !it.wantsPlayback }
        setAirplane(false)
        awaitLog("s10: the network is back", timeoutMs = 30_000, since = stopAt) { "NETWORK_AVAILABLE" in it }
        assertQuiet("s10", stopAt, 10_000)
        assertFalse("the network woke an episode the listener had swiped away",
            logsSince(stopAt).any { "RECOVERY_RESUMED_ON_NETWORK" in it })
        result("s10 notificationOngoingAtSwipe=$ongoing")
    }

    /** The service's media notification - the one carrying its session - with a delete intent. */
    private fun awaitMediaNotification(name: String): Notification {
        val deadline = SystemClock.uptimeMillis() + COMMAND_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            mediaNotificationOrNull()?.let { return it }
            Thread.sleep(100)
        }
        val posted = notificationManager().activeNotifications.map {
            "id=${it.id} channel=${it.notification.channelId} delete=${it.notification.deleteIntent != null}"
        }
        fail("$name: no media notification with a delete intent; posted: $posted")
        error("unreachable")
    }

    private fun mediaNotificationOrNull(): Notification? =
        notificationManager().activeNotifications
            .map { it.notification }
            .firstOrNull { it.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) && it.deleteIntent != null }

    private fun notificationManager() = context.getSystemService(NotificationManager::class.java)

    // ==================== assertions ====================

    private fun assertStopEndedEverything(name: String, since: Int, expectCancelledPhase: String?) {
        awaitLog("$name: the intent was cleared", since = since) { "USER_INTENT_CLEARED" in it && "reason=user_stop" in it }
        if (expectCancelledPhase != null) {
            awaitLog("$name: the armed $expectCancelledPhase retry was cancelled", since = since) {
                "RECOVERY_CANCELLED" in it && "reason=intent_ended" in it && "phase=$expectCancelledPhase" in it
            }
        }
        val stored = awaitStored("$name: the record") { it is PlaybackIntentStore.Stored.Known && !it.wantsPlayback }
        assertTrue("$name: the station is kept for the next Play: $stored", stored is PlaybackIntentStore.Stored.Known)
        assertEquals("$name: Stop leaves the player in IDLE", Player.STATE_IDLE, onPlayer { it.playbackState })
    }

    /** For [ms]: no retry fired, nothing prepared, the player idle and silent. */
    private fun assertQuiet(name: String, since: Int, ms: Long) {
        val deadline = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < deadline) {
            assertFalse("$name: audio came back by itself", onPlayer { it.isPlaying })
            assertEquals("$name: the player left IDLE by itself", Player.STATE_IDLE, onPlayer { it.playbackState })
            Thread.sleep(250)
        }
        val after = logsSince(since)
        val restarted = after.filter {
            "RECOVERY_ATTEMPT" in it || ("STATE_CHANGED" in it && "state=BUFFERING" in it) || "PLAYER_PREPARE" in it
        }
        assertTrue("$name: something started after the Stop: $restarted", restarted.isEmpty())
        assertFalse("$name: an armed retry fired after the Stop",
            after.any { "RECOVERY_ABORTED" in it })
        result("$name quietMs=$ms linesAfterStop=${after.size}")
    }

    // ==================== the network ====================

    /** Cuts the app's uid off: [target] (REJECT or DROP) in [TEST_CHAIN], one jump from OUTPUT. */
    private fun blockNetwork(target: String = "REJECT") {
        val uid = context.applicationInfo.uid
        for (tool in IPTABLES) {
            if (!hasTestChain(tool)) shell("su 0 $tool -N $TEST_CHAIN")
            shell("su 0 $tool -F $TEST_CHAIN")
            shell("su 0 $tool -A $TEST_CHAIN -j $target")
            if (testJumps(tool).isEmpty()) shell("su 0 $tool -I OUTPUT -m owner --uid-owner $uid -j $TEST_CHAIN")
            assertEquals("$tool: one jump into $TEST_CHAIN", 1, testJumps(tool).size)
            assertTrue("$tool: $TEST_CHAIN holds the $target",
                shell("su 0 $tool -S $TEST_CHAIN").lines().any { it.trim().startsWith("-A $TEST_CHAIN -j $target") })
        }
    }

    /**
     * Removes what this class added and nothing else: the OUTPUT rules that jump into
     * [TEST_CHAIN], then the chain. Fails if any trace of the chain is left.
     */
    private fun removeTestNetworkRules(phase: String) {
        val uid = context.applicationInfo.uid
        val report = StringBuilder("phase=$phase")
        val left = mutableListOf<String>()
        for (tool in IPTABLES) {
            val jumps = testJumps(tool)
            for (rule in jumps) shell("su 0 $tool -D ${rule.removePrefix("-A ")}")
            val hadChain = hasTestChain(tool)
            if (hadChain) {
                shell("su 0 $tool -F $TEST_CHAIN")
                shell("su 0 $tool -X $TEST_CHAIN")
            }
            // Someone else's rule for our uid is reported, never removed.
            val foreign = shell("su 0 $tool -S OUTPUT").lines().map { it.trim() }
                .filter { "--uid-owner $uid " in "$it " && !it.endsWith("-j $TEST_CHAIN") }
            report.append(" $tool:jumps=${jumps.size},chain=$hadChain,foreignForUid=${foreign.size}")
            left += shell("su 0 $tool -S").lines().map { it.trim() }
                .filter { line -> line.split(' ').any { it == TEST_CHAIN } }.map { "$tool $it" }
        }
        android.util.Log.i("S1Net", "$report left=${left.size}")
        assertTrue("test iptables rules left after cleanup ($phase): $left", left.isEmpty())
    }

    private fun testJumps(tool: String): List<String> =
        shell("su 0 $tool -S OUTPUT").lines().map { it.trim() }
            .filter { it.startsWith("-A OUTPUT ") && it.endsWith("-j $TEST_CHAIN") }

    private fun hasTestChain(tool: String): Boolean =
        shell("su 0 $tool -S").lines().any { it.trim() == "-N $TEST_CHAIN" }

    private fun setAirplane(on: Boolean) {
        shell("cmd connectivity airplane-mode ${if (on) "enable" else "disable"}")
        airplane = on
        if (!on) {
            val deadline = SystemClock.uptimeMillis() + 30_000
            while (SystemClock.uptimeMillis() < deadline && !hasNetwork()) Thread.sleep(250)
        }
    }

    private fun awaitNoNetwork() {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline && hasNetwork()) Thread.sleep(250)
        assertFalse("airplane mode left a network up", hasNetwork())
        Thread.sleep(500)
    }

    private fun hasNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // ==================== the legacy session (Bluetooth, Auto, media keys) ====================

    /**
     * What a Bluetooth headset, a car or the system's media keys reach: the platform
     * `MediaSession` Media3 keeps beside its own. The key is dispatched to that
     * session directly - `input keyevent` is routed only to a session that has
     * recently played audio, which nothing in this offline class does.
     */
    private fun legacyStop(mediaKey: Boolean) {
        val ui = instrumentation.uiAutomation
        ui.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
        try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val session = manager.getActiveSessions(null).firstOrNull { it.packageName == context.packageName }
                ?: error("no active platform session for ${context.packageName}")
            if (mediaKey) {
                assertTrue(session.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP)))
                assertTrue(session.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_STOP)))
            } else {
                session.transportControls.stop()
            }
        } finally {
            ui.dropShellPermissionIdentity()
        }
    }

    // ==================== the log ====================

    private fun logs(): List<String> =
        shell("logcat -d -v raw -s ${PlaybackLog.TAG}:*").lines().filter { it.isNotBlank() && !it.startsWith("-") }

    private fun logMark(): Int = logs().size

    private fun logsSince(mark: Int): List<String> = logs().drop(mark)

    private fun lastLog(match: (String) -> Boolean): String? = logs().lastOrNull(match)

    private fun awaitLog(
        what: String,
        timeoutMs: Long = COMMAND_TIMEOUT_MS,
        since: Int = 0,
        match: (String) -> Boolean,
    ): String {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            logsSince(since).firstOrNull(match)?.let { return it }
            Thread.sleep(100)
        }
        fail("timed out waiting for $what; last lines: ${logs().takeLast(15)}")
        error("unreachable")
    }

    private fun field(line: String, name: String): String? =
        Regex("(?:^|\\s)$name=(\\S+)").find(line)?.groupValues?.get(1)

    private fun result(line: String) = android.util.Log.i("S1Result", line)

    // ==================== plumbing ====================

    private fun play(stream: String) = command("play", stream)

    private fun command(action: String, stream: String? = null) {
        ServiceUtils.sendUiCommand(context, action, stream)
    }

    private fun drainService() {
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = latch.countDown()
        }
        val manager = LocalBroadcastManager.getInstance(context)
        instrumentation.runOnMainSync {
            manager.registerReceiver(receiver, IntentFilter(SleepTimerContract.BROADCAST_STATE))
        }
        try {
            command(SleepTimerContract.ACTION_SYNC)
            if (!latch.await(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                fail("the service did not answer a sleep_timer_sync within ${COMMAND_TIMEOUT_MS}ms")
            }
        } finally {
            instrumentation.runOnMainSync { manager.unregisterReceiver(receiver) }
        }
    }

    private fun awaitStoppedAndEmpty(what: String) {
        command("stop")
        val deadline = SystemClock.uptimeMillis() + COMMAND_TIMEOUT_MS
        var count = -1
        var playing = true
        while (SystemClock.uptimeMillis() < deadline) {
            count = onPlayer { it.mediaItemCount }
            playing = onPlayer { it.isPlaying }
            if (count == 0 && !playing) return
            Thread.sleep(50)
        }
        fail("timed out waiting for a stopped, empty player at $what - mediaItemCount=$count isPlaying=$playing")
    }

    private fun awaitPlayerState(state: Int, timeoutMs: Long = COMMAND_TIMEOUT_MS) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var seen = -1
        while (SystemClock.uptimeMillis() < deadline) {
            seen = onPlayer { it.playbackState }
            if (seen == state) return
            Thread.sleep(50)
        }
        fail("the player never reached state $state (last $seen)")
    }

    private fun awaitStored(
        what: String,
        check: (PlaybackIntentStore.Stored) -> Boolean,
    ): PlaybackIntentStore.Stored {
        val deadline = SystemClock.uptimeMillis() + COMMAND_TIMEOUT_MS
        var last: PlaybackIntentStore.Stored = PlaybackIntentStore.read(context)
        while (SystemClock.uptimeMillis() < deadline) {
            last = PlaybackIntentStore.read(context)
            if (check(last)) return last
            Thread.sleep(50)
        }
        fail("timed out waiting for $what; the record says $last")
        error("unreachable")
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun muteMusicStream() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        originalMusicVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    }

    private fun restoreMusicVolume() {
        if (originalMusicVolume < 0) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, originalMusicVolume, 0) }
    }

    private fun awaitController(): MediaController {
        controllerFuture?.let { existing ->
            val ready = runCatching { existing.get(0, TimeUnit.MILLISECONDS) }.getOrNull()
            if (ready != null && onMainThread { ready.isConnected }) return ready
        }
        val token = SessionToken(context, ComponentName(context, MediaPlayerService::class.java))
        val future = onMainThread { MediaController.Builder(context, token).buildAsync() }
        controllerFuture = future
        return runCatching { future.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrElse {
            fail("timed out connecting a MediaController: ${it.javaClass.simpleName}")
            error("unreachable")
        }
    }

    private fun releaseController() {
        val future = controllerFuture ?: return
        controllerFuture = null
        instrumentation.runOnMainSync { MediaController.releaseFuture(future) }
    }

    private fun <T> onMainThread(block: () -> T): T {
        var out: T? = null
        instrumentation.runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun <T> onPlayer(block: (MediaController) -> T): T {
        val controller = awaitController()
        return onMainThread { block(controller) }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val COMMAND_TIMEOUT_MS = 10_000L

        /** Past every fast delay the episode could have armed by then (2 s, 4 s + jitter). */
        const val QUIET_AFTER_FAST_MS = 12_000L

        /** The one iptables chain this class owns; cleanup matches nothing else. */
        const val TEST_CHAIN = "myata_s1_test"
        val IPTABLES = listOf("iptables", "ip6tables")
    }
}
