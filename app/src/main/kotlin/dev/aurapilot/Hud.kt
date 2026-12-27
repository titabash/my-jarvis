package dev.aurapilot

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.TextView

/** The look both screens share: light lines on black, which the glasses show as see-through. */
object Hud {
    const val CYAN = 0xFF4FD8FF.toInt()
    const val DIM = 0xFF7FA6B8.toInt()
    const val GOLD = 0xFFFFB547.toInt()
    const val WHITE = 0xFFE8FAFF.toInt()

    fun android.content.Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    fun Activity.label(size: Float, color: Int = DIM, spacing: Float = 0.02f) = TextView(this).apply {
        textSize = size; setTextColor(color); letterSpacing = spacing; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    fun Activity.pill(title: CharSequence, action: (View) -> Unit) = Button(this).apply {
        text = title; textSize = 16f; isAllCaps = false; letterSpacing = 0.04f; stateListAnimator = null
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = dp(52); minimumHeight = dp(52); setPadding(dp(24), 0, dp(24), 0)
        lit(false)
        setOnClickListener(action)
    }

    fun Button.lit(on: Boolean, color: Int = CYAN) {
        val density = resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            cornerRadius = 26 * density
            setColor(Color.argb(if (on) 70 else 18, Color.red(color), Color.green(color), Color.blue(color)))
            setStroke((1.5f * density).toInt(), Color.argb(if (on) 255 else 110, Color.red(color), Color.green(color), Color.blue(color)))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x554FD8FF), shape, null)
        setTextColor(if (on) WHITE else color)
        alpha = if (isEnabled) 1f else 0.35f
    }

    fun Activity.ask(title: Int, message: Int, yes: Int, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(yes) { _, _ -> action() }.show()
    }
}
