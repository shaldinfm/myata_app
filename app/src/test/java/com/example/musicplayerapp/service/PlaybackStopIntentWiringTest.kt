package com.example.musicplayerapp.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Stop from the session ends the listener's intent (S1).
 *
 * `ForwardingPlayer.stop()` is what Media3 calls for `MediaController.stop()`
 * (COMMAND_STOP), the media key STOP and a legacy controller's `onStop` -
 * Bluetooth/AVRCP, Android Auto, Wear. Before S1 it only stopped the ExoPlayer, so
 * `userWantsPlayback`, the durable record and an armed retry all survived it, and
 * the radio came back by itself. The behaviour is pinned on the device by
 * `PlaybackStopIntentServiceTest`; this file pins the wiring that makes it so and
 * the things S1 deliberately did not change.
 */
class PlaybackStopIntentWiringTest {

    private val service: String by lazy {
        listOf(
            File("src/main/java/com/example/musicplayerapp/service/MediaPlayerService.kt"),
            File("app/src/main/java/com/example/musicplayerapp/service/MediaPlayerService.kt"),
        ).firstOrNull { it.isFile }?.readText()?.replace("\r\n", "\n")
            ?: error("cannot locate MediaPlayerService.kt from ${File("").absolutePath}")
    }

    private val forwarding: String by lazy {
        service.substringAfter("val forwardingPlayer = object : ForwardingPlayer(exoPlayer) {")
            .substringBefore("\n        }\n")
    }

    private fun method(name: String): String =
        forwarding.substringAfter("override fun $name() {").substringBefore("\n            }\n")
            .lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")

    @Test
    fun `a session Stop ends the intent before it stops the player`() {
        val stop = method("stop")
        val ends = stop.indexOf("onPlaybackNoLongerWanted(\"user_stop\")")
        val stops = stop.indexOf("super.stop()")
        assertTrue("Stop ends the intent", ends >= 0)
        assertTrue("and still stops the wrapped player", stops >= 0)
        assertTrue("the durable record is written before the player stops", ends < stops)
    }

    @Test
    fun `Stop stays a Stop - no Pause semantics are added to it`() {
        val stop = method("stop")
        assertFalse("Stop does not call pause()", stop.contains("pause()"))
        assertFalse("Stop does not touch playWhenReady", stop.contains("playWhenReady"))
        assertFalse("Stop does not clear the playlist", stop.contains("clearMediaItems"))
        assertTrue("COMMAND_STOP is still offered", forwarding.contains(".add(Player.COMMAND_STOP)"))
    }

    @Test
    fun `Pause is unchanged and ends the intent once on its own path`() {
        val pause = method("pause")
        assertTrue(pause.contains("onPlaybackNoLongerWanted(\"user_pause\")"))
        assertTrue("pause still stops the stream for the live edge", pause.contains("stop()"))
    }

    @Test
    fun `ending the intent cancels every armed attempt and resets the episode`() {
        val ended = service.substringAfter("private fun onPlaybackNoLongerWanted(reason: String) {")
            .substringBefore("\n    }\n")
        assertTrue(ended.contains("PlaybackIntentStore.recordPlaybackNotWanted(this)"))
        assertTrue(ended.contains("userWantsPlayback = false"))
        assertTrue("the fast or slow retry is disarmed", ended.contains("cancelPendingRetry("))
        assertTrue("a parked episode is no longer parked", ended.contains("RecoveryPolicy.onIntentEnded()"))
    }

    @Test
    fun `the late paths that could restart audio all check the intent`() {
        val retry = service.substringAfter("private fun armRetry(").substringBefore("\n    }\n")
        assertTrue("an armed retry that still fires checks the intent", retry.contains("if (!userWantsPlayback)"))
        val recovery = service.substringAfter("private fun startRecovery(").substringBefore("\n    }\n")
        assertTrue("a late error or ENDED arms nothing", recovery.contains("if (!userWantsPlayback)"))
        val regained = service.substringAfter("private fun onNetworkRegained() {").substringBefore("\n    }\n")
        assertTrue("the network wakes only a parked episode", regained.contains("if (!recovery.awaitingNetwork) return"))
    }

    @Test
    fun `only the session calls this Stop - the service's own stops go to the ExoPlayer`() {
        // A service-internal stop routed through ForwardingPlayer.stop() would end the
        // intent where it must not (a retry re-preparing, for instance).
        assertEquals(0, Regex("forwardingPlayer\\.stop\\(\\)").findAll(service).count())
        val internal = Regex("exoPlayer\\.stop\\(\\)").findAll(service).count()
        assertTrue("the service's own stops are still direct: $internal", internal >= 3)
    }
}
