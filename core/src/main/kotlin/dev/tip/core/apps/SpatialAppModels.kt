package dev.tip.core.apps

import dev.tip.core.math.RigidPose

const val SPATIAL_APP_SPEC_VERSION = 1

/** Capabilities declared by a spatial app. Only local UI/state/spatial interaction are safe defaults. */
enum class SpatialCapability {
    LOCAL_UI,
    LOCAL_STATE,
    SPATIAL_INTERACTION,
    LOCAL_TEXT_INPUT,
    SYSTEM_IME,
    NETWORK,
    FILE_READ,
    FILE_WRITE,
    CAMERA,
    MICROPHONE,
    CROSS_APP_INPUT,
}

enum class SpatialInputSource { TOUCH, HAND, VOICE, SYSTEM_IME, VIRTUAL_KEYBOARD }
enum class SpatialUiComponentType { TEXT, BUTTON, TEXT_FIELD }
enum class SpatialAppLifecycle { CREATED, ACTIVE, SUSPENDED, PERMISSION_REQUIRED }
enum class SpatialAppDecision { ALLOWED, DENIED, REJECTED }

data class SpatialUiBounds(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
) {
    init {
        require(x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite())
        require(x >= 0.0 && y >= 0.0 && width > 0.0 && height > 0.0)
        require(x + width <= 1.0 && y + height <= 1.0)
    }

    fun contains(normalizedX: Double, normalizedY: Double): Boolean =
        normalizedX >= x && normalizedX < x + width && normalizedY >= y && normalizedY < y + height
}

/** A deliberately data-only action set. Specs cannot provide executable code or raw GL shaders. */
sealed interface SpatialAppAction {
    val requiredCapability: SpatialCapability
        get() = SpatialCapability.LOCAL_STATE

    data class SetText(val stateKey: String, val value: String) : SpatialAppAction
    data class AppendText(val stateKey: String, val value: String) : SpatialAppAction
    data class ClearText(val stateKey: String) : SpatialAppAction
    data class DeleteLastCharacter(val stateKey: String) : SpatialAppAction
    data class EvaluateArithmetic(
        val expressionKey: String,
        val resultKey: String,
        val errorKey: String,
    ) : SpatialAppAction
}

data class SpatialUiComponent(
    val id: String,
    val type: SpatialUiComponentType,
    /** Normalized coordinates within the app's 2D surface. */
    val bounds: SpatialUiBounds,
    val label: String = "",
    val stateKey: String? = null,
    val action: SpatialAppAction? = null,
    val acceptedInputs: Set<SpatialInputSource> = setOf(SpatialInputSource.TOUCH, SpatialInputSource.HAND),
    /** Secure values are memory-only and are excluded from persistence and audit records. */
    val secure: Boolean = false,
)

data class SpatialAppSpec(
    val specVersion: Int = SPATIAL_APP_SPEC_VERSION,
    /** Stable identifier for the app type, distinct from an installed instance ID. */
    val appId: String,
    val name: String,
    val surfaceWidthUnits: Double,
    val surfaceHeightUnits: Double,
    val requiredCapabilities: Set<SpatialCapability>,
    val initialState: Map<String, String>,
    val components: List<SpatialUiComponent>,
)

data class SpatialAppInstance(
    val instanceId: String,
    val spec: SpatialAppSpec,
    val lifecycle: SpatialAppLifecycle,
    val state: Map<String, String>,
    /** Session-local placement; intentionally not persisted because TIP's map is session-local. */
    val placement: RigidPose?,
    val focusedComponentId: String?,
    val message: String?,
    /** Incremented for any runtime state change, including spatial placement. */
    val revision: Long = 0L,
    /** Incremented only when bitmap-backed UI content or lifecycle visuals change. */
    val surfaceRevision: Long = 0L,
)

data class PersistedSpatialApp(
    val instanceId: String,
    val spec: SpatialAppSpec,
    val state: Map<String, String>,
)

data class SpatialAppAuditEntry(
    val sequence: Long,
    val timestampMs: Long,
    val instanceId: String,
    val event: String,
    val componentId: String? = null,
    val capability: SpatialCapability? = null,
    val decision: SpatialAppDecision,
    /** Must never contain entered text, passwords, or other app state. */
    val detail: String,
)

data class SpatialAppOperationResult(
    val accepted: Boolean,
    val message: String,
    val instance: SpatialAppInstance? = null,
)

data class SpatialAppSpecValidation(val errors: List<String>) {
    val valid: Boolean get() = errors.isEmpty()
}

object SpatialAppSpecValidator {
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private const val MAX_COMPONENTS = 64
    private const val MAX_STATE_ITEMS = 64
    private const val MAX_VALUE_LENGTH = 4096

    fun validate(spec: SpatialAppSpec): SpatialAppSpecValidation {
        val errors = mutableListOf<String>()
        if (spec.specVersion != SPATIAL_APP_SPEC_VERSION) errors += "Unsupported spatial app spec version ${spec.specVersion}"
        if (!idPattern.matches(spec.appId)) errors += "Invalid app ID"
        if (spec.name.isBlank() || spec.name.length > 80) errors += "App name must be 1–80 characters"
        if (!spec.surfaceWidthUnits.isFinite() || spec.surfaceWidthUnits !in 0.1..5.0) errors += "Surface width is out of range"
        if (!spec.surfaceHeightUnits.isFinite() || spec.surfaceHeightUnits !in 0.1..5.0) errors += "Surface height is out of range"
        if (spec.surfaceWidthUnits.isFinite() && spec.surfaceHeightUnits.isFinite() &&
            spec.surfaceWidthUnits > 0.0 && spec.surfaceHeightUnits > 0.0
        ) {
            val aspect = spec.surfaceWidthUnits / spec.surfaceHeightUnits
            if (aspect !in 0.25..4.0) errors += "Surface aspect ratio must be between 1:4 and 4:1"
        }
        if (spec.components.isEmpty() || spec.components.size > MAX_COMPONENTS) errors += "App must contain 1–$MAX_COMPONENTS components"
        if (spec.initialState.size > MAX_STATE_ITEMS) errors += "App state has too many entries"
        spec.initialState.forEach { (key, value) ->
            if (!idPattern.matches(key)) errors += "Invalid state key: $key"
            if (value.length > MAX_VALUE_LENGTH) errors += "Initial state value is too long: $key"
        }
        if (spec.requiredCapabilities.isEmpty() || SpatialCapability.LOCAL_UI !in spec.requiredCapabilities) {
            errors += "App must declare LOCAL_UI"
        }

        val componentIds = mutableSetOf<String>()
        spec.components.forEach { component ->
            if (!idPattern.matches(component.id)) errors += "Invalid component ID: ${component.id}"
            if (!componentIds.add(component.id)) errors += "Duplicate component ID: ${component.id}"
            if (component.label.length > 256) errors += "Component label is too long: ${component.id}"
            if (SpatialInputSource.SYSTEM_IME in component.acceptedInputs &&
                SpatialCapability.SYSTEM_IME !in spec.requiredCapabilities
            ) errors += "Component ${component.id} accepts SYSTEM_IME but the app did not declare it"
            if (SpatialInputSource.VOICE in component.acceptedInputs &&
                SpatialCapability.MICROPHONE !in spec.requiredCapabilities
            ) errors += "Component ${component.id} accepts VOICE but the app did not declare MICROPHONE"
            if (component.stateKey != null && component.stateKey !in spec.initialState) {
                errors += "Unknown state key ${component.stateKey} on ${component.id}"
            }
            if (component.stateKey != null && SpatialCapability.LOCAL_STATE !in spec.requiredCapabilities) {
                errors += "State-bound component ${component.id} requires LOCAL_STATE"
            }
            if (component.type == SpatialUiComponentType.BUTTON && component.action == null) {
                errors += "Button ${component.id} must declare an action"
            }
            if (component.type != SpatialUiComponentType.BUTTON && component.action != null) {
                errors += "Only buttons may declare actions (${component.id})"
            }
            if (component.type == SpatialUiComponentType.TEXT_FIELD) {
                if (component.stateKey == null) errors += "Text field ${component.id} must bind to a state key"
                if (component.acceptedInputs.isEmpty()) errors += "Text field ${component.id} has no accepted input sources"
                if (SpatialCapability.LOCAL_TEXT_INPUT !in spec.requiredCapabilities) {
                    errors += "Text field ${component.id} requires LOCAL_TEXT_INPUT"
                }
                if (SpatialInputSource.SYSTEM_IME in component.acceptedInputs &&
                    SpatialCapability.SYSTEM_IME !in spec.requiredCapabilities
                ) errors += "Text field ${component.id} accepts SYSTEM_IME but the app did not declare it"
                if (SpatialInputSource.VOICE in component.acceptedInputs &&
                    SpatialCapability.MICROPHONE !in spec.requiredCapabilities
                ) errors += "Text field ${component.id} accepts VOICE but the app did not declare MICROPHONE"
                if (component.secure && component.stateKey != null && spec.initialState[component.stateKey].orEmpty().isNotEmpty()) {
                    errors += "Secure field ${component.id} must start empty"
                }
            } else if (component.secure) {
                errors += "Only text fields may be secure (${component.id})"
            }
            val action = component.action ?: return@forEach
            if (action.requiredCapability !in spec.requiredCapabilities) {
                errors += "Action on ${component.id} requires undeclared ${action.requiredCapability}"
            }
            when (action) {
                is SpatialAppAction.SetText -> {
                    checkStateKey(spec, action.stateKey, component.id, errors)
                    if (action.value.length > MAX_VALUE_LENGTH) errors += "Action text is too long: ${component.id}"
                }
                is SpatialAppAction.AppendText -> {
                    checkStateKey(spec, action.stateKey, component.id, errors)
                    if (action.value.length > 256) errors += "Appended text is too long: ${component.id}"
                }
                is SpatialAppAction.ClearText -> checkStateKey(spec, action.stateKey, component.id, errors)
                is SpatialAppAction.DeleteLastCharacter -> checkStateKey(spec, action.stateKey, component.id, errors)
                is SpatialAppAction.EvaluateArithmetic -> {
                    checkStateKey(spec, action.expressionKey, component.id, errors)
                    checkStateKey(spec, action.resultKey, component.id, errors)
                    checkStateKey(spec, action.errorKey, component.id, errors)
                }
            }
        }
        val secureKeys = spec.components.filter { it.secure }.mapNotNull { it.stateKey }.toSet()
        secureKeys.forEach { key ->
            if (spec.components.any { it.stateKey == key && !it.secure }) {
                errors += "Secure state key $key must not be bound to a non-secure component"
            }
        }
        return SpatialAppSpecValidation(errors.distinct())
    }

    private fun checkStateKey(spec: SpatialAppSpec, key: String, componentId: String, errors: MutableList<String>) {
        if (key !in spec.initialState) errors += "Action on $componentId references unknown state key $key"
    }
}
