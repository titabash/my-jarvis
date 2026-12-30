package dev.aurapilot

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.aurapilot.Hud.dp
import dev.aurapilot.Hud.label
import dev.aurapilot.Hud.lit
import dev.aurapilot.Hud.pill

/** The first start: name the agent, make this app the assistant, learn how to call it. */
class WelcomeActivity : Activity() {
    private val muse by lazy { Muse.get(this) }
    private var step = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        step = savedInstanceState?.getInt("step") ?: 0
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("step", step) }
    /** Also after coming back from the system's settings, where the choice is made. */
    override fun onResume() { super.onResume(); if (step != 0 || currentFocus == null) show() }

    private fun go(next: Int) { step = next; show() }

    private fun show() = when (step) {
        0 -> naming()
        1 -> assistant()
        else -> ready()
    }

    private fun naming() {
        val field = nameField(this, muse.agentName)
        lateinit var next: Button
        next = pill(getString(R.string.next)) { AgentName.clean(field.text.toString())?.let { muse.agentName = it; go(1) } ?: field.setError(getString(R.string.name_missing)) }
        page(getString(R.string.name_title), getString(R.string.name_about), field, next.apply { lit(true) })
    }

    private fun assistant() {
        val name = muse.agentName
        if (isAssistant(this)) return page(getString(R.string.assistant_is, name), getString(R.string.assistant_done), pill(getString(R.string.next)) { go(2) }.apply { lit(true) })
        page(getString(R.string.assistant_title, name), getString(R.string.assistant_steps, name, getString(R.string.app_name)),
            pill(getString(R.string.open_settings)) { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }.apply { lit(true) }, pill(getString(R.string.later)) { go(2) })
    }

    private fun ready() {
        val how = if (isAssistant(this)) R.string.ready_home else R.string.ready_app
        page(getString(R.string.ready_title), getString(how, muse.agentName), pill(getString(R.string.start)) {
            muse.welcomed = true
            finish()
        }.apply { lit(true) })
    }

    private fun page(title: String, about: String, vararg controls: View) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            controls.filter { it !is EditText }.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6); marginEnd = dp(6) }) }
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(40), dp(24), dp(40), dp(24))
                addView(label(14f, spacing = 0.12f).apply { text = "${step + 1} / 3" })
                addView(label(30f, Hud.WHITE).apply { text = title; gravity = Gravity.CENTER }, block(12))
                addView(label(18f).apply { text = about; gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }, block(16))
                controls.filterIsInstance<EditText>().forEach { addView(it, block(20)) }
                addView(row, block(28))
            })
        })
    }

    private fun block(top: Int) = LinearLayout.LayoutParams(dp(620), -2).apply { topMargin = dp(top) }

    companion object {
        fun isAssistant(context: Context) = context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)

        fun nameField(activity: Activity, name: String) = EditText(activity).apply {
            setText(name)
            setSelection(text.length)
            hint = AgentName.DEFAULT
            isSingleLine = true
            gravity = Gravity.CENTER
            textSize = 26f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
            filters = arrayOf(InputFilter.LengthFilter(AgentName.LONGEST))
        }
    }
}
