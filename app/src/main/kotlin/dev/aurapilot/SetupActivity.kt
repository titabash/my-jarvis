package dev.aurapilot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.aurapilot.Hud.ask
import dev.aurapilot.Hud.dp
import dev.aurapilot.Hud.label
import dev.aurapilot.Hud.lit
import dev.aurapilot.Hud.pill
import kotlin.concurrent.thread
import org.json.JSONObject

/** What is needed once: pairing, the token, the wake word's sensitivity, and a check of the four operations. */
class SetupActivity : Activity() {
    private val muse by lazy { Muse.get(this) }
    private lateinit var status: TextView
    private lateinit var checks: TextView
    private lateinit var pair: Button
    private lateinit var sensitivity: Button
    private lateinit var pinch: Button
    private lateinit var camera: Button
    private lateinit var name: Button
    private lateinit var effects: Button
    private lateinit var runButton: Button
    private val refresh: () -> Unit = { runOnUiThread(::show) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = label(16f)
        checks = label(16f).apply { setText(R.string.checks_about) }
        pair = pill("") { if (muse.isPairing) muse.closePairing() else askToPair() }
        sensitivity = pill("") { muse.sensitivity = (muse.sensitivity + 1) % WakeWord.CUTOFFS.size; show() }
        pinch = pill("") {
            muse.pinchWanted = !muse.pinchWanted
            if (muse.pinchWanted && !granted(PilotService.HAND_TRACKING)) requestPermissions(arrayOf(PilotService.HAND_TRACKING), 2)
            muse.changed()
        }
        camera = pill("") {
            if (!granted(Manifest.permission.CAMERA)) ask(R.string.camera_title, R.string.camera_consent, R.string.camera_on) {
                muse.cameraWanted = true
                requestPermissions(arrayOf(Manifest.permission.CAMERA), 3)
            } else { muse.cameraWanted = !muse.cameraWanted; show() }
        }
        runButton = pill(getString(R.string.run)) { runChecks() }
        name = pill("") { rename() }
        effects = pill("") { muse.effectsWanted = !muse.effectsWanted; show() }
        var presses = 0
        val target = pill(getString(R.string.target)) { (it as Button).text = "${getString(R.string.target)} ${++presses}" }
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            repeat(60) { i -> addView(label(14f).apply { text = "Row ${i + 1}"; setPadding(0, dp(6), 0, dp(6)) }) }
        }
        fun row(vararg buttons: Button) = LinearLayout(this).apply {
            setPadding(0, dp(10), 0, dp(16))
            buttons.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) }) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(dp(28), dp(20), dp(28), dp(20))
            addView(row(pill("‹ 戻る") { finish() }))
            addView(label(20f, Hud.WHITE, 0.1f).apply { text = "エージェント" })
            addView(row(name, pill("はじめの案内を見る") { startActivity(android.content.Intent(this@SetupActivity, WelcomeActivity::class.java)) }))
            addView(label(20f, Hud.WHITE, 0.1f).apply { text = "接続" })
            addView(status)
            addView(row(pair, pill(getString(R.string.token)) { enterToken() }))
            addView(label(20f, Hud.WHITE, 0.1f).apply { text = "呼びかけ" })
            if (WakeWord.available) {
                addView(label(16f).apply { setText(R.string.sensitivity_about) })
                addView(row(sensitivity))
            }
            addView(label(16f).apply { text = getString(R.string.senses_about, getString(R.string.app_name)) })
            addView(row(pinch))
            addView(label(16f).apply { setText(R.string.camera_about) })
            addView(row(camera, pill("視界スキャンを試す") { button ->
                val service = PilotService.current
                (button as Button).text = when {
                    service == null -> getString(R.string.service_off)
                    service.scan.start() == null -> "スキャン中"
                    else -> "先にカメラをオンにしてください"
                }
                button.postDelayed({ button.text = "視界スキャンを試す" }, 4_000)
            }))
            addView(label(16f).apply { setText(R.string.room_about) })
            addView(row(pill("吹き出しを試す") { PilotService.current?.look?.preview(getString(R.string.room_sample)) }))
            addView(label(16f).apply { setText(R.string.effects_about) })
            addView(row(effects))
            addView(label(16f).apply { text = getString(R.string.assistant_about, getString(R.string.app_name)) })
            addView(row(pill("アシスタントを選ぶ") { startActivity(android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) }))
            addView(label(16f).apply { setText(R.string.shortcut_about) })
            addView(label(16f).apply { setText(R.string.tile_about) })
            addView(row(pill("クイック設定に追加") { button -> TalkTile.offer(this@SetupActivity) { (button as Button).text = it } }))
            addView(label(20f, Hud.WHITE, 0.1f).apply { text = "動作チェック" })
            addView(checks)
            addView(row(runButton, target))
            addView(ScrollView(context).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    override fun onStart() { super.onStart(); muse.listeners += refresh; show() }
    override fun onStop() { muse.listeners -= refresh; super.onStop() }

    private fun show() {
        val paired = muse.store.credentials() != null
        val token = if (muse.store.sdkToken() != null) "登録済み" else "未登録"
        status.text = listOfNotNull("ペアリング: ${if (paired) "済み" else "まだ"}", "SDKトークン: $token", muse.pairingMessage)
            .joinToString("  /  ")
        name.text = "名前  ${muse.agentName}"
        pair.setText(if (muse.isPairing) R.string.cancel_pairing else R.string.pair)
        pair.lit(muse.isPairing)
        sensitivity.setText(listOf(R.string.sensitivity_normal, R.string.sensitivity_high, R.string.sensitivity_highest)[muse.sensitivity])
        pinch.text = "中指ピンチ  ${if (muse.pinchWanted) "オン" else "オフ"}"
        pinch.lit(muse.pinchWanted)
        val sees = muse.cameraWanted && granted(Manifest.permission.CAMERA)
        camera.text = "カメラ  ${if (sees) "オン" else "オフ"}"
        camera.lit(sees)
        effects.text = "操作の演出  ${if (muse.effectsWanted) "オン" else "オフ"}"
        effects.lit(muse.effectsWanted)
        sensitivity.lit(muse.sensitivity > 0)
    }

    private fun askToPair() {
        if (BLUETOOTH.all(::granted)) muse.openPairing() else requestPermissions(BLUETOOTH, 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        when (requestCode) {
            1 -> if (BLUETOOTH.all(::granted)) muse.openPairing()
            3 -> show()
            2 -> { if (!granted(PilotService.HAND_TRACKING)) muse.pinchWanted = false; muse.changed() }
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun rename() {
        val field = WelcomeActivity.nameField(this, muse.agentName)
        AlertDialog.Builder(this).setTitle("エージェントの名前").setView(field).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ -> AgentName.clean(field.text.toString())?.let { muse.agentName = it; show() } }.show()
    }

    private fun enterToken() {
        val field = EditText(this).apply {
            setHint(R.string.token_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle(R.string.token).setView(field).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val token = field.text.toString().trim()
                if (SecretStore.validToken(token)) { muse.store.saveSdkToken(token); show() }
                else status.setText(R.string.token_invalid)
            }.show()
    }

    private fun runChecks() {
        val service = PilotService.current ?: return checks.setText(R.string.service_off)
        runButton.isEnabled = false
        checks.setText(R.string.running)
        val label = getString(R.string.target)
        thread {
            val operations = listOf<Pair<String, () -> JSONObject>>(
                "読む" to service::read,
                "押す (直接)" to { service.tap(label, packageName, gesture = false) },
                "押す (座標)" to { service.tap(label, packageName, gesture = true) },
                "スクロール (直接)" to { service.scroll(Way.DOWN, packageName, gesture = false) },
                "スクロール (座標)" to { service.scroll(Way.DOWN, packageName, gesture = true) },
                "スクショ" to { service.screenshot(packageName) },
            )
            val report = operations.joinToString("  ") { (name, check) ->
                val ok = try {
                    check().getBoolean("ok")
                } catch (e: Exception) {
                    Log.e("AuraPilot", "$name failed", e)
                    false
                }
                "$name: ${if (ok) "OK" else "NG"}"
            }
            runOnUiThread { checks.text = report; runButton.isEnabled = true }
        }
    }

    companion object {
        private val BLUETOOTH = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
    }
}
