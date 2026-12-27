package dev.aurapilot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import org.json.JSONObject
import kotlin.concurrent.thread

/** Commands from adb (see scripts/probe.sh). The full result goes to files/result.json, a summary to adb. */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        thread {
            val result = try {
                run(intent)
            } catch (e: Exception) {
                Log.e("AuraPilot", "command failed", e)
                PilotService.failure(e.toString())
            }
            File(context.filesDir, "result.json").writeText(result.toString(2))
            pending.setResult(if (result.getBoolean("ok")) 0 else 1, null, null)
            pending.finish()
        }
    }

    private fun run(intent: Intent) = PilotService.current?.let { service ->
        val pkg = intent.getStringExtra("pkg")
        val gesture = intent.getStringExtra("via") == "gesture"
        when (val command = intent.getStringExtra("cmd")) {
            "read" -> service.read()
            "tap" -> service.tap(intent.getStringExtra("text").orEmpty(), pkg, gesture)
            "scroll" -> service.scroll(intent.getStringExtra("to") != "up", pkg, gesture)
            "nodes" -> service.nodeDump(pkg)
            "shot" -> service.screenshot(pkg)
            // Exactly what the Muse would get, without a connection.
            "muse" -> ScreenCommands.run(intent.getStringExtra("text").orEmpty(), JSONObject(intent.getStringExtra("params") ?: "{}"))
            // Shows the core for a moment without recording.
            "core" -> JSONObject().put("ok", true).also { Badge.previewMood = CoreView.Mood.valueOf(intent.getStringExtra("text") ?: "LISTENING"); Badge.previewUntil = android.os.SystemClock.elapsedRealtime() + 6_000; Muse.get(service).changed() }
            // Ends a recording without sending it.
            "hush" -> JSONObject().put("ok", true).also { Muse.get(service).voice.cancel() }
            // Whether this device may wake the Muse's machine.
            "wake-muse" -> JSONObject().put("ok", true).put("http", Muse.get(service).tryWake())
            // The wake word detector on a 16 kHz WAV in files/, without the microphone.
            "wake" -> WakeWord(1).use { detector ->
                val pcm = File(service.filesDir, "wake.wav").readBytes().drop(44).chunked(2) { (it[0].toInt() and 0xff or (it[1].toInt() shl 8)).toShort() }
                JSONObject().put("ok", true).put("wakes", pcm.chunked(320).count { detector.heard(it.toShortArray(), it.size) })
            }
            else -> PilotService.failure("unknown command: $command")
        }
    } ?: PilotService.failure("accessibility service is off")
}
