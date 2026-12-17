package dev.tip.spatial.input

import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Optional Android system keyboard. Android supplies the only destination: the currently focused
 * editor's InputConnection. This service has no API for selecting or injecting into another app.
 */
class TipInputMethodService : InputMethodService() {
    private var keyboardRoot: LinearLayout? = null
    private var editorLabel: TextView? = null
    private var shiftOn = false
    private var capsLock = false
    private var secureField = false
    private var numericMode = false
    private var editorPackage: String? = null
    private var inputType = InputType.TYPE_NULL

    override fun onCreateInputView(): View {
        keyboardRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(8))
            setBackgroundColor(Color.rgb(12, 18, 24))
        }
        rebuildKeyboard()
        return keyboardRoot!!
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        inputType = attribute.inputType
        editorPackage = attribute.packageName
        secureField = isSecureInputType(inputType)
        numericMode = isNumericInputType(inputType)
        shiftOn = false
        capsLock = false
        updateDestinationLabel()
        rebuildKeyboard()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        inputType = info.inputType
        editorPackage = info.packageName
        secureField = isSecureInputType(inputType)
        numericMode = isNumericInputType(inputType)
        updateDestinationLabel()
        rebuildKeyboard()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        editorPackage = null
        inputType = InputType.TYPE_NULL
        secureField = false
        numericMode = false
        shiftOn = false
        capsLock = false
        updateDestinationLabel()
        rebuildKeyboard()
    }

    private fun rebuildKeyboard() {
        val root = keyboardRoot ?: return
        root.removeAllViews()
        val target = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        editorLabel = target
        root.addView(target, LinearLayout.LayoutParams.MATCH_PARENT, dp(26))

        val privacy = TextView(this).apply {
            setTextColor(if (secureField) Color.rgb(255, 207, 95) else Color.rgb(151, 174, 186))
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(4))
            text = if (secureField) "Secure editor · no suggestions or clipboard" else "TIP Keyboard · Android focused-editor route"
        }
        root.addView(privacy, LinearLayout.LayoutParams.MATCH_PARENT, dp(24))

        if (numericMode) {
            listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("ABC", "−", "0", ".", "⌫"),
                listOf("Space", "Enter"),
            ).forEach { keys -> addKeyRow(root, keys) }
        } else {
            addKeyRow(root, "qwertyuiop".map { it.toString() })
            addKeyRow(root, "asdfghjkl".map { it.toString() })
            addKeyRow(root, listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"))
            addKeyRow(root, listOf("123", "Caps", ",", "Space", ".", "Enter"))
        }
        updateDestinationLabel()
        val available = isDeliveryAvailable()
        for (index in 2 until root.childCount) {
            val row = root.getChildAt(index) as? LinearLayout ?: continue
            for (childIndex in 0 until row.childCount) row.getChildAt(childIndex).isEnabled = available
        }
    }

    private fun addKeyRow(root: LinearLayout, keys: List<String>) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Keep the key rows compact enough for both portrait phones and landscape spatial use.
        root.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, dp(43))
        keys.forEach { key ->
            val button = Button(this).apply {
                text = keyLabel(key)
                textSize = if (key.length > 1) 11f else 17f
                isAllCaps = false
                setTextColor(Color.WHITE)
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(2), 0, dp(2), 0)
                setBackgroundColor(keyColor(key))
                setOnClickListener { onKeyPressed(key) }
            }
            val weight = when (key) {
                "Space" -> 3f
                "⇧", "⌫", "Enter", "123", "ABC", "Caps" -> 1.4f
                else -> 1f
            }
            row.addView(button, LinearLayout.LayoutParams(0, dp(41), weight).apply {
                setMargins(dp(2), dp(1), dp(2), dp(1))
            })
        }
    }

    private fun onKeyPressed(key: String) {
        if (!isDeliveryAvailable()) {
            updateDestinationLabel()
            return
        }
        when (key) {
            "⇧" -> {
                shiftOn = !shiftOn
                rebuildKeyboard()
            }
            "Caps" -> {
                capsLock = !capsLock
                rebuildKeyboard()
            }
            "123" -> {
                numericMode = true
                rebuildKeyboard()
            }
            "ABC" -> {
                numericMode = false
                rebuildKeyboard()
            }
            "⌫" -> currentInputConnection?.deleteSurroundingTextInCodePoints(1, 0)
            "Space" -> currentInputConnection?.commitText(" ", 1)
            "Enter" -> performEnterAction()
            "−" -> currentInputConnection?.commitText("-", 1)
            else -> commitCharacter(key)
        }
    }

    private fun commitCharacter(value: String) {
        val connection = currentInputConnection ?: return
        val shouldUppercase = shiftOn xor capsLock
        val text = if (value.length == 1 && value[0].isLetter() && shouldUppercase) {
            value.uppercase()
        } else if (shiftOn && value.length == 1) {
            shiftedPunctuation(value[0])?.toString() ?: value
        } else {
            value
        }
        connection.commitText(text, 1)
        if (shiftOn) {
            shiftOn = false
            rebuildKeyboard()
        }
    }

    private fun performEnterAction() {
        val connection = currentInputConnection ?: return
        val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            connection.performEditorAction(action)
        } else {
            connection.commitText("\n", 1)
        }
    }

    private fun updateDestinationLabel() {
        editorLabel?.text = if (!isDeliveryAvailable()) {
            "Text delivery unavailable · focus a standard text field"
        } else {
            "Input destination · ${editorPackage ?: "current Android editor"}"
        }
    }

    private fun isDeliveryAvailable(): Boolean =
        currentInputConnection != null && (inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_NULL

    private fun isSecureInputType(type: Int): Boolean {
        val inputClass = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return (inputClass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun isNumericInputType(type: Int): Boolean {
        val inputClass = type and InputType.TYPE_MASK_CLASS
        return inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE
    }

    private fun keyLabel(key: String): String = when (key) {
        "Space" -> "space"
        "Enter" -> "↵"
        "⇧" -> "⇧"
        "Caps" -> if (capsLock) "⇪" else "Caps"
        else -> key
    }

    private fun keyColor(key: String): Int = when (key) {
        "Enter" -> Color.rgb(28, 117, 107)
        "⌫", "⇧", "123", "ABC", "Caps" -> Color.rgb(43, 61, 72)
        else -> Color.rgb(33, 46, 56)
    }

    private fun shiftedPunctuation(character: Char): Char? = when (character) {
        '1' -> '!'; '2' -> '@'; '3' -> '#'; '4' -> '$'; '5' -> '%'; '6' -> '^'
        '7' -> '&'; '8' -> '*'; '9' -> '('; '0' -> ')'; '-' -> '_'; '=' -> '+'
        ',' -> '<'; '.' -> '>'; '/' -> '?'; ';' -> ':'; '\'' -> '"'; '[' -> '{'; ']' -> '}'
        else -> null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
