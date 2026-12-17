package dev.tip.core.apps

/** A local keyboard key. This is not an Android system-wide injection primitive. */
sealed interface SpatialKeyboardKey {
    data class Character(val value: String) : SpatialKeyboardKey
    data object Backspace : SpatialKeyboardKey
    data object Enter : SpatialKeyboardKey
    data object Shift : SpatialKeyboardKey
    data object CapsLock : SpatialKeyboardKey
    data object ClearFocus : SpatialKeyboardKey
}

data class SpatialKeyboardDestination(val instanceId: String, val componentId: String)

data class SpatialKeyboardSnapshot(
    val destination: SpatialKeyboardDestination?,
    val shift: Boolean,
    val capsLock: Boolean,
    val message: String?,
)

/**
 * Local, focus-bound keyboard routing for declarative TIP text fields. Every edit re-verifies the
 * same active instance and focused component; it never talks to another Android application.
 */
class SpatialKeyboardController(private val runtime: SpatialAppRuntime) {
    private var destination: SpatialKeyboardDestination? = null
    private var shift = false
    private var capsLock = false
    private var message: String? = null

    @Synchronized
    fun snapshot(): SpatialKeyboardSnapshot = SpatialKeyboardSnapshot(destination, shift, capsLock, message)

    @Synchronized
    fun bind(instanceId: String, componentId: String, source: SpatialInputSource = SpatialInputSource.TOUCH): SpatialAppOperationResult {
        destination = null
        shift = false
        capsLock = false
        message = null
        val instance = runtime.instance(instanceId)
            ?: return fail("Unknown app instance")
        val field = instance.spec.components.firstOrNull { it.id == componentId && it.type == SpatialUiComponentType.TEXT_FIELD }
            ?: return fail("Keyboard destination is not a text field", instance)
        val result = runtime.dispatch(instanceId, SpatialAppInputEvent.Focus(componentId, source))
        if (result.accepted) {
            destination = SpatialKeyboardDestination(instanceId, componentId)
            shift = false
            message = null
        } else {
            message = result.message
        }
        return result
    }

    @Synchronized
    fun dispatch(key: SpatialKeyboardKey): SpatialAppOperationResult {
        if (key == SpatialKeyboardKey.Shift) {
            shift = !shift
            message = null
            return success("Shift ${if (shift) "on" else "off"}")
        }
        if (key == SpatialKeyboardKey.CapsLock) {
            capsLock = !capsLock
            message = null
            return success("Caps lock ${if (capsLock) "on" else "off"}")
        }
        if (key == SpatialKeyboardKey.ClearFocus) return clearFocus()

        val target = verifiedDestination() ?: return fail(message ?: "Choose a focused text field first")
        val instance = runtime.instance(target.instanceId) ?: return staleDestination()
        val field = instance.spec.components.firstOrNull { it.id == target.componentId }
            ?: return staleDestination()
        val result = when (key) {
            is SpatialKeyboardKey.Character -> {
                val text = transformCharacter(key.value)
                runtime.dispatch(target.instanceId, SpatialAppInputEvent.TextInput(target.componentId, text, SpatialInputSource.VIRTUAL_KEYBOARD))
            }
            SpatialKeyboardKey.Backspace -> runtime.dispatch(
                target.instanceId,
                SpatialAppInputEvent.DeleteBackward(target.componentId, SpatialInputSource.VIRTUAL_KEYBOARD),
            )
            SpatialKeyboardKey.Enter -> {
                if (field.secure) fail("Enter is disabled for secure fields", instance)
                else runtime.dispatch(target.instanceId, SpatialAppInputEvent.TextInput(target.componentId, "\n", SpatialInputSource.VIRTUAL_KEYBOARD))
            }
            SpatialKeyboardKey.Shift, SpatialKeyboardKey.CapsLock, SpatialKeyboardKey.ClearFocus ->
                fail("Invalid keyboard state transition", instance)
        }
        message = result.message.takeUnless { result.accepted }
        if (result.accepted && key is SpatialKeyboardKey.Character && shift) shift = false
        return result
    }

    @Synchronized
    fun clearFocus(): SpatialAppOperationResult {
        val target = destination ?: run {
            shift = false
            capsLock = false
            message = null
            return success("Keyboard focus cleared")
        }
        val instance = runtime.instance(target.instanceId)
        if (instance?.focusedComponentId != target.componentId) {
            destination = null
            shift = false
            capsLock = false
            message = "Focus changed elsewhere; the new target was left untouched"
            return success(message!!)
        }
        val result = runtime.dispatch(target.instanceId, SpatialAppInputEvent.Focus(null, SpatialInputSource.TOUCH))
        destination = null
        shift = false
        capsLock = false
        message = result.message.takeUnless { result.accepted }
        return result
    }

    private fun verifiedDestination(): SpatialKeyboardDestination? {
        val target = destination ?: return null
        val instance = runtime.instance(target.instanceId)
        if (instance == null || instance.lifecycle != SpatialAppLifecycle.ACTIVE ||
            instance.focusedComponentId != target.componentId
        ) {
            destination = null
            shift = false
            capsLock = false
            message = "Keyboard destination changed; select a field again"
            return null
        }
        return target
    }

    private fun transformCharacter(value: String): String {
        if (value.isEmpty() || value.length > 8) return value
        val shifted = value.map { char ->
            when (char) {
                '1' -> if (shift) '!' else '1'
                '2' -> if (shift) '@' else '2'
                '3' -> if (shift) '#' else '3'
                '4' -> if (shift) '$' else '4'
                '5' -> if (shift) '%' else '5'
                '6' -> if (shift) '^' else '6'
                '7' -> if (shift) '&' else '7'
                '8' -> if (shift) '*' else '8'
                '9' -> if (shift) '(' else '9'
                '0' -> if (shift) ')' else '0'
                '-' -> if (shift) '_' else '-'
                '=' -> if (shift) '+' else '='
                '[' -> if (shift) '{' else '['
                ']' -> if (shift) '}' else ']'
                ';' -> if (shift) ':' else ';'
                '\'' -> if (shift) '"' else '\''
                ',' -> if (shift) '<' else ','
                '.' -> if (shift) '>' else '.'
                '/' -> if (shift) '?' else '/'
                '\\' -> if (shift) '|' else '\\'
                '`' -> if (shift) '~' else '`'
                else -> char
            }
        }.joinToString("")
        return if (shift xor capsLock) shifted.uppercase() else shifted
    }

    private fun staleDestination(): SpatialAppOperationResult {
        destination = null
        shift = false
        capsLock = false
        message = "Keyboard destination changed; select a field again"
        return fail(message!!)
    }

    private fun fail(message: String, instance: SpatialAppInstance? = null) =
        SpatialAppOperationResult(false, message, instance)

    private fun success(message: String) = SpatialAppOperationResult(true, message)
}
