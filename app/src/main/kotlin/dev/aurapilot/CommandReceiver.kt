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

    private val sample get() = PilotService.current?.getString(R.string.room_sample).orEmpty()

    /** The languages the glasses' recognizer has, can fetch, or only offers online. */
    private fun support(context: Context): JSONObject {
        val done = java.util.concurrent.CompletableFuture<JSONObject>()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val recognizer = Dictation.create(context)
            recognizer.checkRecognitionSupport(Dictation.intent(emptyList()), context.mainExecutor, object : android.speech.RecognitionSupportCallback {
                override fun onSupportResult(support: android.speech.RecognitionSupport) {
                    done.complete(JSONObject().put("ok", true).put("installed", org.json.JSONArray(support.installedOnDeviceLanguages))
                        .put("pending", org.json.JSONArray(support.pendingOnDeviceLanguages)).put("supported", org.json.JSONArray(support.supportedOnDeviceLanguages))
                        .put("online", org.json.JSONArray(support.onlineLanguages)))
                    recognizer.destroy()
                }
                override fun onError(error: Int) { done.complete(PilotService.failure("support error $error")); recognizer.destroy() }
            })
        }
        return runCatching { done.get(8, java.util.concurrent.TimeUnit.SECONDS) }.getOrElse { PilotService.failure("no answer") }
    }

    /** What the glasses' recognizer makes of files/dictate.pcm (16 kHz mono), and whether it is a call by name. */
    private fun dictate(context: Context): JSONObject {
        if (!Dictation.available(context)) return PilotService.failure("no recognition on these glasses")
        val muse = Muse.get(context)
        val names = NameCall.spellings(muse.agentName, muse.learnedNames)
        val sound = java.nio.ByteBuffer.wrap(File(context.filesDir, "dictate.pcm").readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        Dictation(context, names).use { dictation ->
            val began = android.os.SystemClock.uptimeMillis()
            var calledAt = -1L
            while (sound.hasRemaining()) {
                dictation.feed(ShortArray(minOf(SAMPLE_RATE / 20, sound.remaining())).also(sound::get))
                Thread.sleep(50) // as if spoken
                if (calledAt < 0 && NameCall.after(dictation.heard, names) != null) calledAt = android.os.SystemClock.uptimeMillis() - began
            }
            val heard = dictation.finish()
            val rest = NameCall.after(heard, names)
            return JSONObject().put("ok", true).put("heard", org.json.JSONArray(heard)).put("called", rest != null).put("stop", rest?.let(NameCall::isStop) == true)
                .put("called_after_ms", calledAt).put("done_after_ms", android.os.SystemClock.uptimeMillis() - began)
        }
    }

    private fun run(intent: Intent) = PilotService.current?.let { service ->
        val pkg = intent.getStringExtra("pkg")
        val gesture = intent.getStringExtra("via") == "gesture"
        when (val command = intent.getStringExtra("cmd")) {
            "dictate" -> dictate(service)
            // How the glasses judge a text's language.
            "language" -> intent.getStringExtra("text").orEmpty().let { text -> val guess = service.language(text)
                JSONObject().put("ok", true).put("guess", guess?.first).put("sure", guess?.second?.toDouble() ?: 0.0).put("foreign", Policy.foreign(text, guess)) }
            "dictate-support" -> support(service)
            "read" -> service.read()
            "tap" -> service.tap(intent.getStringExtra("text").orEmpty(), pkg, gesture)
            "scroll" -> service.scroll(if (intent.getStringExtra("to") == "up") Way.UP else Way.DOWN, pkg, gesture)
            "nodes" -> service.nodeDump(pkg)
            "actions" -> JSONObject().put("ok", true).put("actions", service.systemActionLabels().toString())
            "shot" -> service.screenshot(pkg)
            // Exactly what the Muse would get, without a connection.
            "muse" -> ScreenCommands.run(intent.getStringExtra("text").orEmpty(), JSONObject(intent.getStringExtra("params") ?: "{}"))
            // Shows the core for a moment without recording.
            "core" -> JSONObject().put("ok", true).also { Badge.previewMood = CoreView.Mood.valueOf(intent.getStringExtra("text") ?: "LISTENING"); Badge.previewUntil = android.os.SystemClock.elapsedRealtime() + 6_000; Muse.get(service).changed() }
            // Repeats one effect in the middle of a panel for five seconds, without operating anything.
            "effect" -> service.panels().filter { it.pkg == pkg }.maxByOrNull { it.box.area }?.let { panel ->
                val kind = Effects.Kind.valueOf(intent.getStringExtra("text") ?: "PRESS")
                val x = panel.box.centerX - panel.box.left; val y = panel.box.centerY - panel.box.top
                val until = android.os.SystemClock.uptimeMillis() + 5_000
                while (android.os.SystemClock.uptimeMillis() < until) {
                    if (effectMargin(kind, Box(0, 0, 100, 100)) > 0) service.effects.show(kind, panel, Box(x - 130, y - 45, x + 130, y + 45)) else service.spotlight(kind, panel)
                    android.os.SystemClock.sleep(kind.ms - kind.lead)
                }
                JSONObject().put("ok", true).put("panel", panel.id)
            } ?: PilotService.failure("no panel of $pkg")
            // The drawings alone, as one picture in files/effects.png: a row for each kind, time running to the right.
            "effect-art" -> JSONObject().put("ok", true).also {
                val sheet = android.graphics.Bitmap.createBitmap(6 * 420, Effects.Kind.entries.size * 260, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(sheet).apply { drawColor(0xFF20262B.toInt()) }
                val button = android.graphics.Paint().apply { color = 0xFF4A5560.toInt() }
                Effects.Kind.entries.forEachIndexed { row, kind -> repeat(6) { column ->
                    canvas.save(); canvas.translate(column * 420f, row * 260f); canvas.clipRect(4, 4, 416, 256)
                    val whole = effectMargin(kind, Box(0, 0, 200, 70)) == 0
                    val box = if (whole) android.graphics.RectF(10f, 10f, 410f, 250f) else android.graphics.RectF(110f, 95f, 310f, 165f)
                    canvas.drawRect(box, button)
                    EffectArt.draw(canvas, kind, column / 6f + 0.08f, box, if (whole) 0f else 48f, true)
                    canvas.restore()
                } }
                File(service.filesDir, "effects.png").outputStream().use { out -> sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
            }
            "scan" -> service.scan.start()?.let(PilotService::failure) ?: JSONObject().put("ok", true)
            // What the recognition finds in files/scan-test.jpg, and how long it takes, without the camera.
            "scan-test" -> Scan.detector(service).use { detector ->
                val picture = android.graphics.BitmapFactory.decodeFile(File(service.filesDir, "scan-test.jpg").path)
                val image = com.google.mediapipe.framework.image.BitmapImageBuilder(picture).build()
                val times = mutableListOf<Long>(); var found = ""
                repeat(20) { i -> val t = android.os.SystemClock.uptimeMillis(); found = detector.detectForVideo(image, i + 1L).detections().joinToString { d -> d.categories()[0].let { "${it.categoryName()} ${it.score()}" } + " " + d.boundingBox().toShortString() }; times += android.os.SystemClock.uptimeMillis() - t }
                JSONObject().put("ok", true).put("found", found).put("ms", times.sorted()[10])
            }
            // "What is this?" about files/scan-test.jpg, as the wearer would see it, in files/look.png.
            "look-test" -> {
                val picture = android.graphics.BitmapFactory.decodeFile(File(service.filesDir, "scan-test.jpg").path); val t = android.os.SystemClock.uptimeMillis()
                val sheet = Look.rendered(service, picture, intent.getStringExtra("text") ?: sample)
                File(service.filesDir, "look.png").outputStream().use { sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                JSONObject().put("ok", true).put("ms", android.os.SystemClock.uptimeMillis() - t)
            }
            "settings" -> JSONObject().put("ok", true).also { service.startActivity(Intent(service, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            // The bubble with a made-up answer, without the camera.
            // A picture drawn here, shown as one from the agent would be; or, with a path, a file of the agent's.
            "show" -> kotlin.concurrent.thread(name = "show") {
                val picture = intent.getStringExtra("text")?.let { Show.decode(Muse.get(service).fetch(it, 8 * 1024 * 1024)) } ?: sampleImage()
                android.util.Log.i("AuraPilot", "show: ${service.show.open(picture, "Sample picture", 14_000) ?: "in view"}")
            }.let { JSONObject().put("ok", true) }
            // How long a file of the agent's takes to arrive; nothing of it is shown.
            "fetch-test" -> JSONObject().put("ok", true).also { result ->
                val t = android.os.SystemClock.uptimeMillis()
                try { val bytes = Muse.get(service).fetch(intent.getStringExtra("text") ?: "", 8 * 1024 * 1024); val p = Show.decode(bytes)
                    result.put("bytes", bytes.size).put("ms", android.os.SystemClock.uptimeMillis() - t).put("size", p?.let { "${it.width}x${it.height}" } ?: "no picture")
                } catch (e: Exception) { result.put("ok", false).put("error", e.toString()) }
            }
            "show-art" -> JSONObject().put("ok", true).also {
                val (pw, ph) = fitted(1_600, 900); val w = pw + 2 * Show.EDGE; val h = ph + Show.EDGE + Show.TITLE
                val sheet = android.graphics.Bitmap.createBitmap(2 * w, 2 * h, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(sheet).apply { drawColor(0xFF2A2F33.toInt()) }
                listOf(200L, 600L, 950L, 3_000L).forEachIndexed { i, age ->
                    canvas.save(); canvas.translate(i % 2 * w.toFloat(), i / 2 * h.toFloat())
                    ShowArt().draw(canvas, w.toFloat(), h.toFloat(), sampleImage(), "Sample picture", age, 1f); canvas.restore()
                }
                File(service.filesDir, "show.png").outputStream().use { out -> sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
            }
            "bubble" -> JSONObject().put("ok", true).also { service.look.preview(intent.getStringExtra("text") ?: sample) }
            "bubble-art" -> JSONObject().put("ok", true).also {
                val sheet = android.graphics.Bitmap.createBitmap(2 * Look.ROOM_WIDE, 2 * Look.ROOM_HIGH, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(sheet).apply { drawColor(0xFF2A2F33.toInt()) }
                listOf(Look.Stage.AIM to 150L, Look.Stage.READ to 900L, Look.Stage.TELL to 1_500L, Look.Stage.TELL to 9_000L).forEachIndexed { i, (stage, since) ->
                    canvas.save(); canvas.translate(i % 2 * Look.ROOM_WIDE.toFloat(), i / 2 * Look.ROOM_HIGH.toFloat()); canvas.clipRect(0, 0, Look.ROOM_WIDE - 4, Look.ROOM_HIGH - 4)
                    // A small thing, one off to the left, and a large one, each with others around.
                    fun at(l: Float, t: Float, r: Float, b: Float) = android.graphics.RectF(l, t, r, b)
                    val box = listOf(at(850f, 400f, 1_050f, 600f), at(850f, 400f, 1_050f, 600f), at(560f, 380f, 760f, 680f), at(600f, 230f, 1_350f, 780f))[i]
                    val art = LookArt()
                    if (i == 2) listOf("Book" to at(820f, 640f, 1_010f, 740f), "Cup" to at(1_330f, 380f, 1_470f, 530f)).forEach { (name, r) -> art.other(canvas, r, name, 5_000, 1f) }
                    art.draw(canvas, Look.ROOM_WIDE.toFloat(), Look.ROOM_HIGH.toFloat(), box, stage, if (i == 0) since else 5_000, since, sample, 1f)
                    canvas.restore()
                }
                File(service.filesDir, "bubble.png").outputStream().use { out -> sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
            }
            "scan-stop" -> JSONObject().put("ok", true).also { service.scan.stop() }
            // Moves or widens the scan's frames, when they do not lie on the things: {"dx": 40, "dy": -20, "span": 2088}
            "scan-fit" -> JSONObject(intent.getStringExtra("params") ?: "{}").let { p ->
                val old = Scan.fit(service)
                val new = ScanFit(p.optDouble("span", old.span.toDouble()).toFloat(), p.optDouble("dx", old.dx.toDouble()).toFloat(), p.optDouble("dy", old.dy.toDouble()).toFloat())
                Scan.fit(service, new); JSONObject().put("ok", true).put("fit", new.toString())
            }
            // The scan as drawn at some moments, with made-up things, in files/scan.png.
            "scan-art" -> JSONObject().put("ok", true).also {
                val sheet = android.graphics.Bitmap.createBitmap(2 * Scan.WIDTH, 2 * Scan.HEIGHT, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(sheet).apply { drawColor(0xFF2A2F33.toInt()) }
                listOf(550L, 1_150L, 1_500L, 9_000L).forEachIndexed { i, age ->
                    fun mark(label: String, score: Float, from: Long, l: Float, t: Float, r: Float, b: Float) = if (age < from) null else Mark(from.toInt(), label, score, android.graphics.RectF(l, t, r, b), age - from, 0)
                    canvas.save(); canvas.translate(i % 2 * Scan.WIDTH.toFloat(), i / 2 * Scan.HEIGHT.toFloat()); canvas.clipRect(0, 0, Scan.WIDTH - 4, Scan.HEIGHT - 4)
                    val marks = listOfNotNull(mark("laptop", 0.94f, 900, 470f, 230f, 800f, 470f), mark("cup", 0.88f, 1_050, 880f, 390f, 960f, 490f),
                        mark("potted plant", 0.76f, 1_250, 130f, 130f, 290f, 400f), mark("person", 0.97f, 1_400, 330f, 120f, 440f, 400f))
                    ScanArt(Things.names(service)).draw(canvas, Scan.WIDTH.toFloat(), Scan.HEIGHT.toFloat(), ScanMoment(age, Scan.WHOLE_MS - age, Scan.WHOLE_MS, marks.size, marks.isNotEmpty(), i * 9f - 6, "21:47", 82))
                    for (m in marks) {
                        val x = Scan.PLATE_WIDE / 2 - m.box.centerX(); val y = Scan.PLATE_HIGH / 2 - m.box.centerY()
                        fun here(r: android.graphics.RectF) = android.graphics.RectF(r).apply { offset(x, y) }
                        canvas.save(); canvas.translate(-x, -y)
                        ScanArt(Things.names(service)).one(canvas, Scan.PLATE_WIDE.toFloat(), Scan.PLATE_HIGH.toFloat(), Mark(m.id, m.label, m.score, here(m.box), m.age, m.gone), m.label == "laptop", 1f, marks.filter { it !== m }.map { here(it.box) })
                        canvas.restore()
                    }
                    canvas.restore()
                }
                File(service.filesDir, "scan.png").outputStream().use { out -> sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
            }
            // Ends a recording without sending it.
            "hush" -> JSONObject().put("ok", true).also { Muse.get(service).voice.cancel() }
            // Whether this device may wake the Muse's machine.
            "wake-muse" -> JSONObject().put("ok", true).put("http", Muse.get(service).tryWake())
            else -> PilotService.failure("unknown command: $command")
        }
    } ?: PilotService.failure("accessibility service is off")

    /** Hills under a sun. */
    private fun sampleImage() = android.graphics.Bitmap.createBitmap(1_600, 900, android.graphics.Bitmap.Config.ARGB_8888).also { sheet ->
        val canvas = android.graphics.Canvas(sheet); val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(0xFFF2B98A.toInt()); paint.color = 0xFFFFF1C9.toInt(); canvas.drawCircle(1_100f, 330f, 130f, paint)
        listOf(0xFFB8708A.toInt() to 520f, 0xFF7A5080.toInt() to 640f, 0xFF3F3560.toInt() to 760f).forEachIndexed { i, (color, y) ->
            paint.color = color
            canvas.drawPath(android.graphics.Path().apply { moveTo(0f, 900f); for (x in 0..1_600 step 20) lineTo(x.toFloat(), y + 60 * kotlin.math.sin(x / (170f + 40 * i) + i * 2)); lineTo(1_600f, 900f); close() }, paint)
        }
    }
}
