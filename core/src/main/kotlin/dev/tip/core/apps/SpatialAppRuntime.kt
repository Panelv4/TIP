package dev.tip.core.apps

import dev.tip.core.math.RigidPose
import java.util.UUID
import kotlin.math.abs

sealed interface SpatialAppInputEvent {
    /** A pointer/hand activation is accepted only when its screen-space hit matches this target. */
    data class Activate(
        val expectedComponentId: String,
        val normalizedX: Double,
        val normalizedY: Double,
        val source: SpatialInputSource,
    ) : SpatialAppInputEvent

    data class Focus(
        val targetComponentId: String?,
        val source: SpatialInputSource,
    ) : SpatialAppInputEvent

    data class TextInput(
        val targetComponentId: String,
        val text: String,
        val source: SpatialInputSource,
    ) : SpatialAppInputEvent

    data class DeleteBackward(
        val targetComponentId: String,
        val source: SpatialInputSource,
    ) : SpatialAppInputEvent
}

/** A capability authorizer is supplied by the host; undeclared or unapproved access fails closed. */
fun interface SpatialCapabilityAuthorizer {
    fun isGranted(appId: String, capability: SpatialCapability): Boolean
}

/** Safe, local-only capabilities do not cross an OS or network trust boundary. */
object SafeLocalSpatialCapabilityAuthorizer : SpatialCapabilityAuthorizer {
    private val safeCapabilities = setOf(
        SpatialCapability.LOCAL_UI,
        SpatialCapability.LOCAL_STATE,
        SpatialCapability.SPATIAL_INTERACTION,
        SpatialCapability.LOCAL_TEXT_INPUT,
    )

    override fun isGranted(appId: String, capability: SpatialCapability): Boolean =
        capability in safeCapabilities
}

interface SpatialAppStore {
    fun loadAll(): List<PersistedSpatialApp>
    fun save(app: PersistedSpatialApp)
    fun delete(instanceId: String)
}

interface SpatialAppAuditStore {
    fun loadRecent(limit: Int): List<SpatialAppAuditEntry>
    fun append(entry: SpatialAppAuditEntry)
}

/** Declarative, data-only app runtime. It never loads app-supplied code, shaders, or scripts. */
class SpatialAppRuntime(
    private val appStore: SpatialAppStore = InMemorySpatialAppStore(),
    private val authorizer: SpatialCapabilityAuthorizer = SafeLocalSpatialCapabilityAuthorizer,
    private val auditStore: SpatialAppAuditStore = InMemorySpatialAppAuditStore(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val newInstanceId: () -> String = { UUID.randomUUID().toString() },
) {
    private val instances = linkedMapOf<String, SpatialAppInstance>()
    private val auditEntries = mutableListOf<SpatialAppAuditEntry>()
    private var auditSequence = 0L

    /** Non-null when persistence or audit recovery failed; callers should surface this diagnostic. */
    var storageDiagnostic: String? = null
        private set

    init {
        restoreAudit()
        restoreApps()
    }

    @Synchronized
    fun createInstance(spec: SpatialAppSpec): SpatialAppOperationResult {
        val instanceId = newInstanceId()
        val validation = SpatialAppSpecValidator.validate(spec)
        if (!validation.valid) {
            record(instanceId, "create", decision = SpatialAppDecision.REJECTED, detail = "Invalid app spec")
            return failure("Invalid app spec: ${validation.errors.joinToString()}")
        }
        if (instanceId.isBlank() || instanceId in instances) {
            record(instanceId.ifBlank { "invalid-instance-id" }, "create", decision = SpatialAppDecision.REJECTED, detail = "Invalid instance identity")
            return failure("Could not allocate a unique app instance ID")
        }
        if (instances.size >= MAX_APP_INSTANCES) {
            record(instanceId, "create", SpatialAppDecision.REJECTED, "Spatial app instance limit reached")
            return failure("Maximum of $MAX_APP_INSTANCES spatial app instances reached")
        }

        val missing = missingCapabilities(spec)
        val lifecycle = if (missing.isEmpty()) SpatialAppLifecycle.ACTIVE else SpatialAppLifecycle.PERMISSION_REQUIRED
        val candidate = SpatialAppInstance(
            instanceId = instanceId,
            spec = spec.deepCopy(),
            lifecycle = lifecycle,
            state = spec.initialState.toMap(),
            placement = null,
            focusedComponentId = null,
            message = if (missing.isEmpty()) null else permissionMessage(missing),
            revision = 0L,
        )
        if (!record(
                instanceId,
                "create",
                decision = if (missing.isEmpty()) SpatialAppDecision.ALLOWED else SpatialAppDecision.DENIED,
                detail = if (missing.isEmpty()) "Validated declarative app instance created" else "Instance awaits capability authorization",
            )
        ) return failure("Audit log unavailable; app was not created")

        if (lifecycle == SpatialAppLifecycle.ACTIVE && !persist(candidate)) {
            record(instanceId, "create", decision = SpatialAppDecision.REJECTED, detail = "Instance persistence failed")
            return failure("App storage failed; app was not created")
        }
        instances[instanceId] = candidate
        return SpatialAppOperationResult(
            accepted = true,
            message = if (missing.isEmpty()) "App created" else permissionMessage(missing),
            instance = candidate,
        )
    }

    @Synchronized
    fun instance(instanceId: String): SpatialAppInstance? = instances[instanceId]

    @Synchronized
    fun snapshot(): List<SpatialAppInstance> = instances.values.toList()

    @Synchronized
    fun recentAudit(): List<SpatialAppAuditEntry> = auditEntries.toList()

    @Synchronized
    fun resumeInstance(instanceId: String): SpatialAppOperationResult {
        val current = instances[instanceId] ?: return reject(instanceId, "resume", "Unknown app instance")
        val missing = missingCapabilities(current.spec)
        if (missing.isNotEmpty()) {
            val pending = current.copy(
                lifecycle = SpatialAppLifecycle.PERMISSION_REQUIRED,
                focusedComponentId = null,
                message = permissionMessage(missing),
                revision = current.revision + 1,
                surfaceRevision = current.surfaceRevision + 1,
            )
            instances[instanceId] = pending
            record(instanceId, "resume", decision = SpatialAppDecision.DENIED, detail = "Required capability is not authorized")
            return SpatialAppOperationResult(false, permissionMessage(missing), pending)
        }
        val resumed = current.copy(
            lifecycle = SpatialAppLifecycle.ACTIVE,
            focusedComponentId = null,
            message = null,
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
        )
        if (!record(instanceId, "resume", SpatialAppDecision.ALLOWED, "Instance resumed") || !persist(resumed)) {
            record(instanceId, "resume", SpatialAppDecision.REJECTED, "Instance could not be resumed safely")
            return failure("App could not be resumed safely", current)
        }
        instances[instanceId] = resumed
        return SpatialAppOperationResult(true, "App resumed", resumed)
    }

    @Synchronized
    fun suspendInstance(instanceId: String): SpatialAppOperationResult {
        val current = instances[instanceId] ?: return reject(instanceId, "suspend", "Unknown app instance")
        if (current.lifecycle == SpatialAppLifecycle.SUSPENDED) return SpatialAppOperationResult(true, "App already suspended", current)
        val suspended = current.copy(
            lifecycle = SpatialAppLifecycle.SUSPENDED,
            focusedComponentId = null,
            message = "Suspended",
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
        )
        if (!record(instanceId, "suspend", SpatialAppDecision.ALLOWED, "Instance suspended") || !persist(suspended)) {
            record(instanceId, "suspend", SpatialAppDecision.REJECTED, "Instance could not be suspended safely")
            return failure("App could not be suspended safely", current)
        }
        instances[instanceId] = suspended
        return SpatialAppOperationResult(true, "App suspended", suspended)
    }

    @Synchronized
    fun terminateInstance(instanceId: String): SpatialAppOperationResult {
        if (instanceId !in instances) return reject(instanceId, "terminate", "Unknown app instance")
        if (!record(instanceId, "terminate", SpatialAppDecision.ALLOWED, "Termination requested")) {
            return failure("Audit log unavailable; instance was not terminated", instances[instanceId])
        }
        try {
            appStore.delete(instanceId)
        } catch (_: Exception) {
            record(instanceId, "terminate", SpatialAppDecision.REJECTED, "Instance storage could not be removed")
            return failure("App storage could not be removed", instances[instanceId])
        }
        instances.remove(instanceId)
        record(instanceId, "terminate", SpatialAppDecision.ALLOWED, "Instance terminated and state removed")
        return SpatialAppOperationResult(true, "App terminated")
    }

    /** Placement is session-local; the spatial map itself is deliberately not persisted. */
    @Synchronized
    fun moveInstance(instanceId: String, pose: RigidPose): SpatialAppOperationResult {
        val current = activeInstance(instanceId, "move") ?: return inactiveFailure(instanceId)
        if (!hasDeclaredAndGranted(current, SpatialCapability.SPATIAL_INTERACTION)) {
            return reject(instanceId, "move", "SPATIAL_INTERACTION is not declared and authorized", current)
        }
        val orientationNorm = pose.orientation.normSquared()
        if (!pose.isFinite() || !orientationNorm.isFinite() || orientationNorm <= 1e-12 ||
            maxOf(abs(pose.position.x), abs(pose.position.y), abs(pose.position.z)) > MAX_POSITION_UNITS
        ) return reject(instanceId, "move", "Invalid spatial transform", current)

        val moved = current.copy(
            placement = pose.copy(orientation = pose.orientation.normalized()),
            revision = current.revision + 1,
            message = null,
        )
        if (!record(instanceId, "move", SpatialAppDecision.ALLOWED, "Own app surface placement changed")) {
            return failure("Audit log unavailable; placement was not changed", current)
        }
        instances[instanceId] = moved
        return SpatialAppOperationResult(true, "App moved", moved)
    }

    @Synchronized
    fun unplaceInstance(instanceId: String): SpatialAppOperationResult {
        val current = activeInstance(instanceId, "unplace") ?: return inactiveFailure(instanceId)
        if (!hasDeclaredAndGranted(current, SpatialCapability.SPATIAL_INTERACTION)) {
            return reject(instanceId, "unplace", "SPATIAL_INTERACTION is not declared and authorized", current)
        }
        val updated = current.copy(placement = null, revision = current.revision + 1)
        if (!record(instanceId, "unplace", SpatialAppDecision.ALLOWED, "Own app surface removed from the spatial map")) {
            return failure("Audit log unavailable; placement was not changed", current)
        }
        instances[instanceId] = updated
        return SpatialAppOperationResult(true, "App unplaced", updated)
    }

    @Synchronized
    fun resizeInstance(instanceId: String, widthUnits: Double, heightUnits: Double): SpatialAppOperationResult {
        val current = activeInstance(instanceId, "resize") ?: return inactiveFailure(instanceId)
        if (!hasDeclaredAndGranted(current, SpatialCapability.SPATIAL_INTERACTION)) {
            return reject(instanceId, "resize", "SPATIAL_INTERACTION is not declared and authorized", current)
        }
        val resizedSpec = current.spec.copy(surfaceWidthUnits = widthUnits, surfaceHeightUnits = heightUnits)
        val validation = SpatialAppSpecValidator.validate(resizedSpec)
        if (!validation.valid) return reject(instanceId, "resize", "Requested surface size is out of range", current)
        val resized = current.copy(
            spec = resizedSpec,
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
            message = null,
        )
        if (!record(instanceId, "resize", SpatialAppDecision.ALLOWED, "Own app surface size changed") || !persist(resized)) {
            record(instanceId, "resize", SpatialAppDecision.REJECTED, "Resized instance could not be saved")
            return failure("App size could not be saved", current)
        }
        instances[instanceId] = resized
        return SpatialAppOperationResult(true, "App resized", resized)
    }

    @Synchronized
    fun dispatch(instanceId: String, event: SpatialAppInputEvent): SpatialAppOperationResult {
        val current = activeInstance(instanceId, "input") ?: return inactiveFailure(instanceId)
        val result = when (event) {
            is SpatialAppInputEvent.Activate -> dispatchActivate(current, event)
            is SpatialAppInputEvent.Focus -> dispatchFocus(current, event)
            is SpatialAppInputEvent.TextInput -> dispatchTextInput(current, event)
            is SpatialAppInputEvent.DeleteBackward -> dispatchDeleteBackward(current, event)
        }
        return result
    }

    private fun dispatchActivate(
        current: SpatialAppInstance,
        event: SpatialAppInputEvent.Activate,
    ): SpatialAppOperationResult {
        if (!event.normalizedX.isFinite() || !event.normalizedY.isFinite() ||
            event.normalizedX !in 0.0..<1.0 || event.normalizedY !in 0.0..<1.0
        ) return reject(current.instanceId, "activate", "Invalid interaction point", current, event.expectedComponentId)
        val hit = current.spec.components.asReversed().firstOrNull {
            it.type != SpatialUiComponentType.TEXT && it.bounds.contains(event.normalizedX, event.normalizedY)
        }
        if (hit == null || hit.id != event.expectedComponentId) {
            return reject(current.instanceId, "activate", "Focus target did not match spatial hit test", current, event.expectedComponentId)
        }
        if (!acceptsInput(current, hit, event.source)) {
            return reject(current.instanceId, "activate", "Input source is not authorized for target", current, hit.id)
        }
        if (hit.type == SpatialUiComponentType.TEXT_FIELD) {
            val focused = current.copy(
                focusedComponentId = hit.id,
                message = null,
                revision = current.revision + 1,
                surfaceRevision = current.surfaceRevision + 1,
            )
            if (!record(current.instanceId, "focus", SpatialAppDecision.ALLOWED, "Text field focus verified", hit.id)) {
                return failure("Audit log unavailable; focus was not changed", current)
            }
            instances[current.instanceId] = focused
            return SpatialAppOperationResult(true, "Text field focused", focused)
        }
        val action = hit.action ?: return reject(current.instanceId, "activate", "Button has no validated action", current, hit.id)
        if (!hasDeclaredAndGranted(current, action.requiredCapability)) {
            return reject(current.instanceId, "activate", "Action capability is not declared and authorized", current, hit.id, action.requiredCapability)
        }
        val updatedState = applyAction(current.state, action)
        if (updatedState == null) return reject(current.instanceId, "activate", "Action could not be applied", current, hit.id)
        val updated = current.copy(
            state = updatedState,
            message = null,
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
        )
        if (!record(current.instanceId, "activate", SpatialAppDecision.ALLOWED, "Validated local action applied", hit.id, action.requiredCapability) || !persist(updated)) {
            record(current.instanceId, "activate", SpatialAppDecision.REJECTED, "Action result could not be saved", hit.id, action.requiredCapability)
            return failure("Action result could not be saved", current)
        }
        instances[current.instanceId] = updated
        return SpatialAppOperationResult(true, "Action completed", updated)
    }

    private fun dispatchFocus(
        current: SpatialAppInstance,
        event: SpatialAppInputEvent.Focus,
    ): SpatialAppOperationResult {
        val target = event.targetComponentId?.let { id -> current.spec.components.firstOrNull { it.id == id } }
        if (event.targetComponentId != null) {
            val field = target
            if (field == null || field.type != SpatialUiComponentType.TEXT_FIELD || !acceptsInput(current, field, event.source)) {
                return reject(current.instanceId, "focus", "Focus target is not a verified text field", current, event.targetComponentId)
            }
        }
        if (event.targetComponentId == null && event.source == SpatialInputSource.SYSTEM_IME) {
            return reject(current.instanceId, "focus", "System IME cannot clear app focus", current)
        }
        val updated = current.copy(
            focusedComponentId = event.targetComponentId,
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
            message = null,
        )
        if (!record(current.instanceId, "focus", SpatialAppDecision.ALLOWED, "Focus target verified", event.targetComponentId)) {
            return failure("Audit log unavailable; focus was not changed", current)
        }
        instances[current.instanceId] = updated
        return SpatialAppOperationResult(true, "Focus updated", updated)
    }

    private fun dispatchTextInput(
        current: SpatialAppInstance,
        event: SpatialAppInputEvent.TextInput,
    ): SpatialAppOperationResult {
        val component = current.spec.components.firstOrNull { it.id == event.targetComponentId }
        if (component == null || component.type != SpatialUiComponentType.TEXT_FIELD || component.stateKey == null ||
            current.focusedComponentId != component.id || !acceptsInput(current, component, event.source)
        ) {
            return reject(current.instanceId, "text_input", "Input destination is not the focused verified field", current, event.targetComponentId)
        }
        val key = component.stateKey
        if (component.secure && event.source == SpatialInputSource.SYSTEM_IME) {
            return reject(current.instanceId, "text_input", "Secure field is blocked from unverified system input", current, component.id)
        }
        if (event.text.length > MAX_INPUT_CHARS || event.text.any { it == '\u0000' || (Character.isISOControl(it) && it != '\n' && it != '\t') }) {
            return reject(current.instanceId, "text_input", "Input text is invalid or too long", current, component.id)
        }
        val prior = current.state[key].orEmpty()
        if (prior.length + event.text.length > MAX_STATE_VALUE_CHARS) {
            return reject(current.instanceId, "text_input", "Input exceeds the bounded field length", current, component.id)
        }
        val updated = current.copy(
            state = current.state + (key to (prior + event.text)),
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
            message = null,
        )
        if (!record(current.instanceId, "text_input", SpatialAppDecision.ALLOWED, "Text input routed to verified field", component.id) || !persist(updated)) {
            record(current.instanceId, "text_input", SpatialAppDecision.REJECTED, "Text input could not be saved", component.id)
            return failure("Text input could not be saved", current)
        }
        instances[current.instanceId] = updated
        return SpatialAppOperationResult(true, "Text input accepted", updated)
    }

    private fun dispatchDeleteBackward(
        current: SpatialAppInstance,
        event: SpatialAppInputEvent.DeleteBackward,
    ): SpatialAppOperationResult {
        val component = current.spec.components.firstOrNull { it.id == event.targetComponentId }
        if (component == null || component.type != SpatialUiComponentType.TEXT_FIELD || component.stateKey == null ||
            current.focusedComponentId != component.id || !acceptsInput(current, component, event.source)
        ) {
            return reject(current.instanceId, "delete_backward", "Editing destination is not the focused verified field", current, event.targetComponentId)
        }
        val key = component.stateKey
        if (component.secure && event.source == SpatialInputSource.SYSTEM_IME) {
            return reject(current.instanceId, "delete_backward", "Secure field is blocked from unverified system input", current, component.id)
        }
        val previous = current.state[key].orEmpty()
        val updated = current.copy(
            state = current.state + (key to deleteLastCodePoint(previous)),
            revision = current.revision + 1,
            surfaceRevision = current.surfaceRevision + 1,
            message = null,
        )
        if (!record(current.instanceId, "delete_backward", SpatialAppDecision.ALLOWED, "Backward delete routed to verified field", component.id) || !persist(updated)) {
            record(current.instanceId, "delete_backward", SpatialAppDecision.REJECTED, "Edit could not be saved", component.id)
            return failure("Edit could not be saved", current)
        }
        instances[current.instanceId] = updated
        return SpatialAppOperationResult(true, "Character deleted", updated)
    }

    private fun deleteLastCodePoint(value: String): String {
        if (value.isEmpty()) return value
        val last = value.last()
        return if (Character.isLowSurrogate(last) && value.length > 1 && Character.isHighSurrogate(value[value.lastIndex - 1])) {
            value.dropLast(2)
        } else {
            value.dropLast(1)
        }
    }

    private fun applyAction(state: Map<String, String>, action: SpatialAppAction): Map<String, String>? {
        return try {
            when (action) {
                is SpatialAppAction.SetText -> {
                    if (action.value.length > MAX_STATE_VALUE_CHARS) return null
                    state + (action.stateKey to action.value)
                }
                is SpatialAppAction.AppendText -> {
                    val combined = state[action.stateKey].orEmpty() + action.value
                    if (combined.length > MAX_STATE_VALUE_CHARS) return null
                    state + (action.stateKey to combined)
                }
                is SpatialAppAction.ClearText -> state + (action.stateKey to "")
                is SpatialAppAction.DeleteLastCharacter -> state + (action.stateKey to deleteLastCodePoint(state[action.stateKey].orEmpty()))
                is SpatialAppAction.EvaluateArithmetic -> {
                    val expression = state[action.expressionKey].orEmpty()
                    try {
                        state + mapOf(
                            action.resultKey to SafeArithmeticEvaluator.evaluate(expression),
                            action.errorKey to "",
                        )
                    } catch (_: IllegalArgumentException) {
                        state + mapOf(action.resultKey to "", action.errorKey to "Invalid expression")
                    }
                }
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun acceptsInput(
        instance: SpatialAppInstance,
        component: SpatialUiComponent,
        source: SpatialInputSource,
    ): Boolean {
        if (source !in component.acceptedInputs) return false
        val requiredCapability = when (source) {
            SpatialInputSource.SYSTEM_IME -> SpatialCapability.SYSTEM_IME
            SpatialInputSource.VOICE -> SpatialCapability.MICROPHONE
            SpatialInputSource.VIRTUAL_KEYBOARD -> SpatialCapability.LOCAL_TEXT_INPUT
            SpatialInputSource.TOUCH, SpatialInputSource.HAND -> null
        }
        if (requiredCapability != null && !hasDeclaredAndGranted(instance, requiredCapability)) return false
        return true
    }

    private fun activeInstance(instanceId: String, event: String): SpatialAppInstance? {
        val current = instances[instanceId] ?: run {
            record(instanceId, event, SpatialAppDecision.REJECTED, "Unknown app instance")
            return null
        }
        if (current.lifecycle != SpatialAppLifecycle.ACTIVE) {
            record(instanceId, event, SpatialAppDecision.REJECTED, "App instance is not active")
            return null
        }
        val missing = missingCapabilities(current.spec)
        if (missing.isNotEmpty()) {
            val pending = current.copy(
                lifecycle = SpatialAppLifecycle.PERMISSION_REQUIRED,
                focusedComponentId = null,
                message = permissionMessage(missing),
                revision = current.revision + 1,
                surfaceRevision = current.surfaceRevision + 1,
            )
            instances[instanceId] = pending
            record(instanceId, event, SpatialAppDecision.DENIED, "A required capability is no longer authorized")
            return null
        }
        return current
    }

    private fun inactiveFailure(instanceId: String): SpatialAppOperationResult =
        failure(instances[instanceId]?.message ?: "App is not active", instances[instanceId])

    private fun missingCapabilities(spec: SpatialAppSpec): Set<SpatialCapability> =
        spec.requiredCapabilities.filterNot { safeIsGranted(spec.appId, it) }.toSet()

    private fun hasDeclaredAndGranted(instance: SpatialAppInstance, capability: SpatialCapability): Boolean =
        capability in instance.spec.requiredCapabilities && safeIsGranted(instance.spec.appId, capability)

    private fun safeIsGranted(appId: String, capability: SpatialCapability): Boolean =
        try {
            authorizer.isGranted(appId, capability)
        } catch (_: Exception) {
            false
        }

    private fun persist(instance: SpatialAppInstance): Boolean = try {
        appStore.save(toPersisted(instance))
        true
    } catch (_: Exception) {
        storageDiagnostic = "App persistence failed"
        false
    }

    private fun toPersisted(instance: SpatialAppInstance): PersistedSpatialApp {
        val secureKeys = instance.spec.components.filter { it.secure }.mapNotNull { it.stateKey }.toSet()
        val sanitizedSpec = instance.spec.copy(
            initialState = instance.spec.initialState.mapValues { (key, value) -> if (key in secureKeys) "" else value },
        )
        val sanitizedState = instance.state.mapValues { (key, value) -> if (key in secureKeys) "" else value }
        return PersistedSpatialApp(instance.instanceId, sanitizedSpec, sanitizedState)
    }

    private fun restoreAudit() {
        try {
            val loaded = auditStore.loadRecent(AUDIT_LIMIT).takeLast(AUDIT_LIMIT)
            auditEntries.addAll(loaded)
            auditSequence = loaded.maxOfOrNull { it.sequence } ?: 0L
        } catch (_: Exception) {
            storageDiagnostic = "Audit log could not be loaded"
        }
    }

    private fun restoreApps() {
        val savedApps = try {
            appStore.loadAll()
        } catch (_: Exception) {
            storageDiagnostic = "App instances could not be loaded"
            return
        }
        savedApps.take(MAX_RESTORED_INSTANCES).forEach { saved ->
            try {
                val secureKeys = saved.spec.components.filter { it.secure }.mapNotNull { it.stateKey }.toSet()
                val sanitizedSpec = saved.spec.copy(
                    initialState = saved.spec.initialState.mapValues { (key, value) -> if (key in secureKeys) "" else value },
                )
                val validation = SpatialAppSpecValidator.validate(sanitizedSpec)
                if (!validation.valid || saved.instanceId.isBlank() || saved.instanceId in instances ||
                    saved.state.keys.any { it !in sanitizedSpec.initialState.keys }
                ) return@forEach
                val restoredState = sanitizedSpec.initialState.toMutableMap()
                saved.state.forEach { (key, value) ->
                    if (key in restoredState && key !in secureKeys && value.length <= MAX_STATE_VALUE_CHARS) {
                        restoredState[key] = value
                    }
                }
                secureKeys.forEach { key -> restoredState[key] = "" }
                val missing = missingCapabilities(sanitizedSpec)
                val lifecycle = if (missing.isNotEmpty()) SpatialAppLifecycle.PERMISSION_REQUIRED else SpatialAppLifecycle.SUSPENDED
                instances[saved.instanceId] = SpatialAppInstance(
                    instanceId = saved.instanceId,
                    spec = sanitizedSpec,
                    lifecycle = lifecycle,
                    state = restoredState.toMap(),
                    placement = null,
                    focusedComponentId = null,
                    message = if (missing.isNotEmpty()) permissionMessage(missing) else "Restored; resume to continue",
                    revision = 0L,
                )
            } catch (_: Exception) {
                // Ignore a single malformed persisted instance; the rest of the registry remains usable.
            }
        }
    }

    private fun record(
        instanceId: String,
        event: String,
        decision: SpatialAppDecision,
        detail: String,
        componentId: String? = null,
        capability: SpatialCapability? = null,
    ): Boolean {
        val entry = SpatialAppAuditEntry(
            sequence = ++auditSequence,
            timestampMs = nowMs().coerceAtLeast(0L),
            instanceId = instanceId,
            event = event,
            componentId = componentId,
            capability = capability,
            decision = decision,
            detail = detail.take(160),
        )
        return try {
            auditStore.append(entry)
            auditEntries += entry
            if (auditEntries.size > AUDIT_LIMIT) auditEntries.removeAt(0)
            true
        } catch (_: Exception) {
            storageDiagnostic = "Audit log write failed"
            false
        }
    }

    private fun reject(
        instanceId: String,
        event: String,
        message: String,
        current: SpatialAppInstance? = instances[instanceId],
        componentId: String? = null,
        capability: SpatialCapability? = null,
    ): SpatialAppOperationResult {
        record(instanceId, event, SpatialAppDecision.REJECTED, message, componentId, capability)
        return failure(message, current)
    }

    private fun failure(message: String, instance: SpatialAppInstance? = null) =
        SpatialAppOperationResult(false, message, instance)

    private fun permissionMessage(missing: Set<SpatialCapability>) =
        "Capability authorization required: ${missing.joinToString { it.name }}"

    private fun SpatialAppSpec.deepCopy(): SpatialAppSpec = copy(
        requiredCapabilities = requiredCapabilities.toSet(),
        initialState = initialState.toMap(),
        components = components.map { it.copy(acceptedInputs = it.acceptedInputs.toSet()) },
    )

    companion object {
        private const val MAX_POSITION_UNITS = 1_000.0
        private const val MAX_INPUT_CHARS = 1_024
        private const val MAX_STATE_VALUE_CHARS = 4_096
        private const val MAX_APP_INSTANCES = 16
        private const val MAX_RESTORED_INSTANCES = MAX_APP_INSTANCES
        private const val AUDIT_LIMIT = 512
    }
}
