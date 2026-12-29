package dev.tip.spatial.virtual

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.tip.core.virtual.CalculatorSession

/**
 * Interactive calculator rendered as an Android View, anchored over its virtual-screen
 * object by the panel host. All arithmetic lives in the pure-Kotlin [CalculatorSession];
 * this view only forwards keypad tokens and paints the display.
 */
class CalculatorPanelView(context: Context, onClose: () -> Unit) : LinearLayout(context) {

    private val session = CalculatorSession()
    private val display = TextView(context)

    init {
        orientation = VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
        background = roundedBackground(0xE61B2B38.toInt(), 0xFF3E7C8C.toInt())

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "Calculator"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(closeButton(onClose))
        addView(header)

        display.apply {
            text = session.display
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = roundedBackground(0xFF0D161F.toInt(), 0xFF2A4152.toInt())
        }
        addView(display, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)).apply { setMargins(0, dp(6), 0, dp(8)) })

        val rows = listOf(
            listOf("C", "⌫", "(", ")"),
            listOf("7", "8", "9", "÷"),
            listOf("4", "5", "6", "×"),
            listOf("1", "2", "3", "−"),
            listOf("0", ".", "%", "="),
        )
        rows.forEach { row ->
            val rowLayout = LinearLayout(context).apply { orientation = HORIZONTAL }
            row.forEach { label ->
                rowLayout.addView(keyButton(label), LayoutParams(0, dp(46), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            addView(rowLayout)
        }
    }

    private fun keyButton(label: String): Button = Button(context).apply {
        text = label
        textSize = 16f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = roundedBackground(if (label == "=") 0xFF1F7A6D.toInt() else 0xFF243B4D.toInt(), 0xFF35536B.toInt())
        setOnClickListener { onKey(label) }
    }

    private fun onKey(label: String) {
        when (label) {
            "C" -> session.clear()
            "⌫" -> session.backspace()
            "=" -> session.equals()
            else -> session.append(label)
        }
        display.text = session.display
    }

    private fun closeButton(onClose: () -> Unit): Button = Button(context).apply {
        text = "✕"
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = roundedBackground(0xFF243B4D.toInt(), 0xFF35536B.toInt())
        setOnClickListener { onClose() }
    }

    private fun roundedBackground(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
