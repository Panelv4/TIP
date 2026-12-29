package dev.tip.core.agent

import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.TrackingState
import dev.tip.core.voice.VoiceCommandRouter
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.PanelContent
import dev.tip.core.workspace.SpatialObject
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceSnapshot
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Small, closed vocabulary for spatial intent. Provider output is always parsed into one of these
 * values; it is never interpreted as source code, a shell command, a URL to execute, or an app API.
 */
sealed interface SpatialAction {
    val type: String

    data class PlaceObject(
        val kind: SpatialObjectKind,
        val name: String,
        /** Camera-optical frame, in explicitly arbitrary map units. */
        val distance: Double = 0.9,
        val offsetX: Double = 0.0,
        val offsetY: Double = 0.0,
    ) : SpatialAction { override val type = "place_object" }

    /** Translate in current camera-optical axes; this never invents a hand or a metric position. */
    data class TranslateObject(
        val objectId: String,
        val dx: Double,
        val dy: Double,
        val dz: Double,
    ) : SpatialAction { override val type = "translate_object" }

    data class ResizeObject(val objectId: String, val factor: Double) : SpatialAction {
        override val type = "resize_object"
    }

    data class RotateObject(val objectId: String, val degrees: Double) : SpatialAction {
        override val type = "rotate_object"
    }

    /**
     * Opens an interactive virtual-screen panel in the scene. Placement rules are identical
     * to [PlaceObject] (fresh TRACKING pose, arbitrary map units). [source] is only meaningful
     * for YouTube panels: a search query, URL, or video id.
     */
    data class OpenVirtualPanel(
        val content: PanelContent,
        val name: String,
        val source: String? = null,
        val distance: Double = 0.9,
        val offsetX: Double = 0.0,
        val offsetY: Double = 0.0,
    ) : SpatialAction { override val type = "open_virtual_panel" }

    /** Changes what an existing YouTube virtual panel is playing. */
    data class SetPanelSource(val objectId: String, val source: String) : SpatialAction {
        override val type = "set_panel_source"
    }

    data class SelectObject(val objectId: String?) : SpatialAction { override val type = "select_object" }
    data class DeleteObject(val objectId: String) : SpatialAction { override val type = "delete_object" }
    data object ClearWorkspace : SpatialAction { override val type = "clear_workspace" }
    data object QueryWorkspace : SpatialAction { override val type = "query_workspace" }
    data class Say(val text: String) : SpatialAction { override val type = "say" }
    data class Remember(val note: String) : SpatialAction { override val type = "remember" }
    data class AskUser(val question: String) : SpatialAction { override val type = "ask_user" }
    data class Done(val summary: String) : SpatialAction { override val type = "done" }
    data class Fail(val reason: String) : SpatialAction { override val type = "fail" }
}

data class SpatialAgentObservation(
    val trackingState: TrackingState,
    val trackingConfidence: Double,
    /** Null unless the caller has a current, valid camera pose in this map session. */
    val cameraPose: RigidPose?,
    val handTrackingState: String,
    val workspace: WorkspaceSnapshot,
    val memoryNotes: List<String> = emptyList(),
    val mapScaleStatus: String = "ARBITRARY_MAP_UNITS",
) {
    init {
        require(trackingConfidence.isFinite() && trackingConfidence in 0.0..1.0)
        require(cameraPose == null || cameraPose.isFinite())
        require(handTrackingState.length <= 64)
        require(mapScaleStatus.length <= 64)
        require(memoryNotes.size <= MAX_MEMORY_NOTES)
        require(memoryNotes.all { it.length <= MAX_MEMORY_NOTE_LENGTH })
    }

    val hasCurrentCameraPose: Boolean
        get() = trackingState == TrackingState.TRACKING && cameraPose?.isFinite() == true

    internal fun fingerprint(): String = buildString {
        append(trackingState.name).append('|').append(workspace.selectedObjectId).append('|')
        workspace.objects.sortedBy { it.id }.forEach { obj ->
            append(obj.id).append(':')
            append(obj.pose.position.x.toBits()).append(',')
            append(obj.pose.position.y.toBits()).append(',')
            append(obj.pose.position.z.toBits()).append(',')
            append(obj.pose.orientation.w.toBits()).append(',')
            append(obj.pose.orientation.x.toBits()).append(',')
            append(obj.pose.orientation.y.toBits()).append(',')
            append(obj.pose.orientation.z.toBits()).append(',')
            append(obj.scale.x.toBits()).append(',').append(obj.scale.y.toBits()).append(',').append(obj.scale.z.toBits()).append(';')
        }
    }.hashCode().toString(16)

    private companion object {
        const val MAX_MEMORY_NOTES = 40
        const val MAX_MEMORY_NOTE_LENGTH = 500
    }
}

data class SpatialAgentRequest(
    val task: String,
    val stepIndex: Int,
    val maxSteps: Int,
    val observation: SpatialAgentObservation,
    val recentHistory: List<String>,
)

data class SpatialAgentDecision(
    val action: SpatialAction,
    val message: String? = null,
)

/** Provider boundary: local rule-based, on-device, or explicitly configured remote implementations. */
interface SpatialModelProvider {
    val displayName: String
    /** True means the provider transmits task/scene context off-device and requires user consent. */
    val requiresRemoteSpatialConsent: Boolean get() = false
    fun nextAction(request: SpatialAgentRequest, cancellation: SpatialAgentCancellation): SpatialAgentDecision
}

interface SpatialAgentCancellation {
    fun isCancelled(): Boolean
    /** Register an operation such as disconnecting an in-flight HTTP request. */
    fun onCancel(callback: () -> Unit): AutoCloseable
}

/** Thread-safe cancellation token; cancellation callbacks are best-effort and never block the caller. */
class SpatialAgentCancellationToken : SpatialAgentCancellation {
    private val cancelled = AtomicBoolean(false)
    private val nextRegistration = AtomicLong(0L)
    private val callbacks = ConcurrentHashMap<Long, () -> Unit>()

    override fun isCancelled(): Boolean = cancelled.get() || Thread.currentThread().isInterrupted

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        callbacks.values.toList().forEach { callback -> runCatching(callback) }
        callbacks.clear()
    }

    override fun onCancel(callback: () -> Unit): AutoCloseable {
        if (isCancelled()) {
            runCatching(callback)
            return AutoCloseable { }
        }
        val id = nextRegistration.incrementAndGet()
        callbacks[id] = callback
        if (isCancelled() && callbacks.remove(id) != null) runCatching(callback)
        return AutoCloseable { callbacks.remove(id) }
    }
}

interface SpatialAgentMemory {
    fun notes(): List<String>
    fun remember(note: String)
}

class InMemorySpatialAgentMemory(private val maximumNotes: Int = 40) : SpatialAgentMemory {
    private val values = ArrayList<String>()

    init { require(maximumNotes > 0) }

    @Synchronized
    override fun notes(): List<String> = values.toList()

    @Synchronized
    override fun remember(note: String) {
        val value = note.trim().take(MAX_NOTE_LENGTH)
        require(value.isNotBlank())
        values.remove(value)
        values.add(value)
        while (values.size > maximumNotes) values.removeAt(0)
    }

    private companion object { const val MAX_NOTE_LENGTH = 500 }
}

fun interface SpatialAgentApproval {
    /** Only destructive workspace operations currently request approval. False means no execution. */
    fun approve(action: SpatialAction, cancellation: SpatialAgentCancellation): Boolean
}

data class SpatialAgentConfig(
    val maxSteps: Int = 8,
    val maxObjectsCreatedPerRun: Int = 8,
    val maxRuntimeMs: Long = 90_000L,
    val allowRemoteSpatialContext: Boolean = false,
    val repeatedActionLimit: Int = 2,
) {
    init {
        require(maxSteps in 1..32)
        require(maxObjectsCreatedPerRun in 1..32)
        require(maxRuntimeMs in 1_000L..600_000L)
        require(repeatedActionLimit in 2..5)
    }
}

enum class SpatialAgentRunStatus { COMPLETED, NEEDS_USER_INPUT, NEEDS_APPROVAL, CANCELLED, FAILED, LIMIT_REACHED }

data class SpatialAgentStep(
    val index: Int,
    val actionName: String,
    val message: String,
    val verified: Boolean,
    val elapsedMs: Long,
)

data class SpatialAgentRunResult(
    val status: SpatialAgentRunStatus,
    val message: String,
    val providerName: String,
    val steps: List<SpatialAgentStep>,
) {
    val verifiedActionCount: Int get() = steps.count {
        it.verified && it.actionName in setOf("place_object", "translate_object", "resize_object", "rotate_object", "select_object", "delete_object", "clear_workspace", "open_virtual_panel", "set_panel_source")
    }
}

/**
 * Provider-neutral observe → reason → validate/policy → act → verify loop for the local TIP scene.
 * It intentionally has no Android, networking, image-upload or executable-code path.
 */
class SpatialAgent(
    private val provider: SpatialModelProvider,
    private val workspace: WorkspaceState,
    private val observe: () -> SpatialAgentObservation,
    private val memory: SpatialAgentMemory,
    private val approval: SpatialAgentApproval = SpatialAgentApproval { _, _ -> false },
    private val config: SpatialAgentConfig = SpatialAgentConfig(),
    private val onProgress: (String) -> Unit = {},
) {
    private val claimed = AtomicBoolean(false)

    fun run(task: String, cancellation: SpatialAgentCancellation): SpatialAgentRunResult {
        if (!claimed.compareAndSet(false, true)) {
            return result(SpatialAgentRunStatus.FAILED, "This agent run has already been used.", emptyList())
        }
        val cleanTask = task.trim().take(MAX_TASK_LENGTH)
        if (cleanTask.isBlank()) return result(SpatialAgentRunStatus.FAILED, "Enter a spatial task first.", emptyList())
        if (provider.requiresRemoteSpatialConsent && !config.allowRemoteSpatialContext) {
            return result(
                SpatialAgentRunStatus.FAILED,
                "Remote spatial context is disabled. Explicitly enable provider sharing in settings before using this provider.",
                emptyList(),
            )
        }

        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + config.maxRuntimeMs * 1_000_000L
        val steps = ArrayList<SpatialAgentStep>()
        val history = ArrayList<String>()
        val repeats = HashMap<String, Int>()
        var createdCount = 0

        for (stepIndex in 0 until config.maxSteps) {
            if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped.", steps)
            if (System.nanoTime() >= deadlineNs) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached; no more actions were sent.", steps)
            }

            val before = try {
                observe()
            } catch (error: Exception) {
                return result(SpatialAgentRunStatus.FAILED, "Could not observe the current spatial workspace.", steps)
            }
            if (System.nanoTime() >= deadlineNs) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached before the next model request.", steps)
            }
            val request = SpatialAgentRequest(cleanTask, stepIndex, config.maxSteps, before, history.takeLast(MAX_HISTORY))
            val decision = try {
                provider.nextAction(request, cancellation)
            } catch (_: CancellationException) {
                return result(SpatialAgentRunStatus.CANCELLED, "Stopped.", steps)
            } catch (error: Exception) {
                if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped.", steps)
                return result(SpatialAgentRunStatus.FAILED, safeError(error), steps)
            }
            if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped.", steps)
            if (System.nanoTime() >= deadlineNs) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached while waiting for the provider.", steps)
            }

            validateAction(decision.action)?.let { reason ->
                return result(SpatialAgentRunStatus.FAILED, "Rejected invalid spatial action: $reason", steps)
            }
            val actionKey = "${before.fingerprint()}|${decision.action}"
            val actionRepeats = (repeats[actionKey] ?: 0) + 1
            repeats[actionKey] = actionRepeats
            if (actionRepeats >= config.repeatedActionLimit) {
                return result(
                    SpatialAgentRunStatus.FAILED,
                    "Stopped a repeated action loop because the workspace did not change.",
                    steps,
                )
            }

            val stepStartedNs = System.nanoTime()
            val decisionMessage = decision.message?.trim()?.take(MAX_MESSAGE_LENGTH).orEmpty()
            when (val action = decision.action) {
                is SpatialAction.Done -> {
                    val message = action.summary.trim().ifBlank { decisionMessage.ifBlank { "Task complete." } }
                    addStep(steps, stepIndex, action, message, verified = true, startedNs = stepStartedNs)
                    return result(SpatialAgentRunStatus.COMPLETED, message, steps)
                }
                is SpatialAction.Fail -> {
                    val message = action.reason.trim().ifBlank { "The spatial agent could not complete the task." }
                    addStep(steps, stepIndex, action, message, verified = true, startedNs = stepStartedNs)
                    return result(SpatialAgentRunStatus.FAILED, message, steps)
                }
                is SpatialAction.AskUser -> {
                    val question = action.question.trim()
                    addStep(steps, stepIndex, action, question, verified = true, startedNs = stepStartedNs)
                    return result(SpatialAgentRunStatus.NEEDS_USER_INPUT, question, steps)
                }
                is SpatialAction.Say -> {
                    val message = action.text.trim()
                    addStep(steps, stepIndex, action, message, verified = true, startedNs = stepStartedNs)
                    history += "${historyTag(action)}: $message"
                    continue
                }
                is SpatialAction.QueryWorkspace -> {
                    val message = workspaceSummary(before)
                    addStep(steps, stepIndex, action, message, verified = true, startedNs = stepStartedNs)
                    history += "${historyTag(action)}: $message"
                    continue
                }
                is SpatialAction.Remember -> {
                    if (!hasExplicitMemoryIntent(cleanTask)) {
                        return result(SpatialAgentRunStatus.FAILED, "Local memory can only be changed when the task explicitly asks TIP to remember something.", steps)
                    }
                    if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped before local memory was changed.", steps)
                    if (System.nanoTime() >= deadlineNs) {
                        return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached before local memory was changed.", steps)
                    }
                    val verified = try {
                        memory.remember(action.note)
                        memory.notes().any { it == action.note.trim().take(MAX_MEMORY_NOTE_LENGTH) }
                    } catch (_: Exception) {
                        false
                    }
                    val message = if (verified) "Saved to this device's local spatial-agent memory." else "Could not verify the local memory update."
                    addStep(steps, stepIndex, action, message, verified, startedNs = stepStartedNs)
                    if (!verified) return result(SpatialAgentRunStatus.FAILED, message, steps)
                    history += "${historyTag(action)}: $message"
                    continue
                }
                is SpatialAction.DeleteObject, SpatialAction.ClearWorkspace -> {
                    val approved = try {
                        approval.approve(action, cancellation)
                    } catch (_: Exception) {
                        false
                    }
                    if (!approved) {
                        val status = if (isCancelled(cancellation)) SpatialAgentRunStatus.CANCELLED else SpatialAgentRunStatus.NEEDS_APPROVAL
                        val message = if (status == SpatialAgentRunStatus.CANCELLED) "Stopped." else "Destructive action was not approved and was not executed."
                        addStep(steps, stepIndex, action, message, verified = status == SpatialAgentRunStatus.CANCELLED, startedNs = stepStartedNs)
                        return result(status, message, steps)
                    }
                }
                else -> Unit
            }

            if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped before the action was applied.", steps)
            if (System.nanoTime() >= deadlineNs) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached before the action was applied.", steps)
            }
            if ((decision.action is SpatialAction.PlaceObject || decision.action is SpatialAction.OpenVirtualPanel) && createdCount >= config.maxObjectsCreatedPerRun) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Object-creation limit reached for this run.", steps)
            }

            // Model calls and human approvals can take seconds. Refresh immediately before mutation
            // so camera-relative actions never reuse the pose from an old request snapshot.
            val actionObservation = try {
                observe()
            } catch (_: Exception) {
                return result(SpatialAgentRunStatus.FAILED, "Could not refresh the workspace before applying the action.", steps)
            }
            if (isCancelled(cancellation)) return result(SpatialAgentRunStatus.CANCELLED, "Stopped before the action was applied.", steps)
            if (System.nanoTime() >= deadlineNs) {
                return result(SpatialAgentRunStatus.LIMIT_REACHED, "Spatial agent time limit reached before the action was applied.", steps)
            }
            val applyResult = applyAction(decision.action, actionObservation)
            if (applyResult.failure != null) {
                addStep(steps, stepIndex, decision.action, applyResult.failure, verified = false, startedNs = stepStartedNs)
                return result(SpatialAgentRunStatus.FAILED, applyResult.failure, steps)
            }
            if (decision.action is SpatialAction.PlaceObject || decision.action is SpatialAction.OpenVirtualPanel) createdCount++

            val after = try {
                observe()
            } catch (_: Exception) {
                addStep(steps, stepIndex, decision.action, "Action applied, but the post-action observation failed.", false, stepStartedNs)
                return result(SpatialAgentRunStatus.FAILED, "Could not verify the spatial action.", steps)
            }
            val verified = verify(decision.action, applyResult.objectId, applyResult.expectedVector, applyResult.expectedOrientation, after)
            val baseMessage = applyResult.message
            val detail = decisionMessage.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
            val message = if (verified) "$baseMessage Verified.$detail" else "$baseMessage Verification failed; stopping without repeating it.$detail"
            addStep(steps, stepIndex, decision.action, message, verified, stepStartedNs)
            if (!verified) return result(SpatialAgentRunStatus.FAILED, message, steps)
            history += "${historyTag(decision.action)}: ${message.take(MAX_HISTORY_ENTRY_LENGTH)}"
        }

        return result(SpatialAgentRunStatus.LIMIT_REACHED, "Step limit reached; no further actions were executed.", steps)
    }

    private data class ApplyResult(
        val message: String,
        val objectId: String? = null,
        val expectedVector: Vec3? = null,
        val expectedOrientation: Quaternion? = null,
        val failure: String? = null,
    )

    private fun applyAction(action: SpatialAction, before: SpatialAgentObservation): ApplyResult {
        val cameraPose = before.cameraPose
        fun command(value: WorkspaceCommand): ApplyResult {
            val now = System.nanoTime().coerceAtLeast(1L)
            val requestId = "agent-${UUID.randomUUID()}"
            val applied = workspace.apply(
                AgentCommandEnvelope(WORKSPACE_PROTOCOL_VERSION, requestId, now, value),
            )
            return if (applied.accepted) ApplyResult(applied.message) else ApplyResult(applied.message, failure = applied.message)
        }

        return when (action) {
            is SpatialAction.PlaceObject -> {
                if (!before.hasCurrentCameraPose || cameraPose == null) {
                    return ApplyResult("Placement requires a current TRACKING camera pose.", failure = "Placement requires a current TRACKING camera pose.")
                }
                val id = "spatial-${UUID.randomUUID()}"
                val local = Vec3(action.offsetX, action.offsetY, action.distance)
                val objectPose = RigidPose(cameraPose.transformPoint(local), cameraPose.orientation.normalized())
                val applied = command(
                    WorkspaceCommand.CreateObject(
                        objectId = id,
                        name = action.name.trim(),
                        kind = action.kind,
                        pose = objectPose,
                        dimensions = WorkspaceState.defaultDimensions(action.kind),
                    ),
                )
                if (applied.failure != null) applied else applied.copy(objectId = id)
            }
            is SpatialAction.OpenVirtualPanel -> {
                if (!before.hasCurrentCameraPose || cameraPose == null) {
                    return ApplyResult("Placement requires a current TRACKING camera pose.", failure = "Placement requires a current TRACKING camera pose.")
                }
                val id = "spatial-${UUID.randomUUID()}"
                val local = Vec3(action.offsetX, action.offsetY, action.distance)
                val objectPose = RigidPose(cameraPose.transformPoint(local), cameraPose.orientation.normalized())
                val applied = command(
                    WorkspaceCommand.CreateObject(
                        objectId = id,
                        name = action.name.trim(),
                        kind = SpatialObjectKind.VIRTUAL_SCREEN,
                        pose = objectPose,
                        dimensions = WorkspaceState.defaultDimensions(SpatialObjectKind.VIRTUAL_SCREEN),
                        panelContent = action.content,
                        panelSource = action.source,
                    ),
                )
                if (applied.failure != null) applied else applied.copy(objectId = id)
            }
            is SpatialAction.SetPanelSource -> {
                val objectValue = before.workspace.objects.firstOrNull { it.id == action.objectId }
                    ?: return ApplyResult("Object ${action.objectId} no longer exists.", failure = "Object ${action.objectId} no longer exists.")
                if (objectValue.panelContent != PanelContent.YOUTUBE) {
                    return ApplyResult("Only a YouTube virtual panel can change its source.", failure = "Only a YouTube virtual panel can change its source.")
                }
                val applied = command(WorkspaceCommand.SetPanelSource(action.objectId, action.source))
                if (applied.failure != null) applied else applied.copy(objectId = action.objectId)
            }
            is SpatialAction.TranslateObject -> {
                if (!before.hasCurrentCameraPose || cameraPose == null) {
                    return ApplyResult("Moving an object requires a current TRACKING camera pose.", failure = "Moving an object requires a current TRACKING camera pose.")
                }
                val objectValue = before.workspace.objects.firstOrNull { it.id == action.objectId }
                    ?: return ApplyResult("Object ${action.objectId} no longer exists.", failure = "Object ${action.objectId} no longer exists.")
                val delta = cameraPose.orientation.rotate(Vec3(action.dx, action.dy, action.dz))
                val target = objectValue.pose.position + delta
                val applied = command(WorkspaceCommand.MoveObject(action.objectId, objectValue.pose.copy(position = target)))
                if (applied.failure != null) applied else applied.copy(objectId = action.objectId, expectedVector = target)
            }
            is SpatialAction.ResizeObject -> {
                val objectValue = before.workspace.objects.firstOrNull { it.id == action.objectId }
                    ?: return ApplyResult("Object ${action.objectId} no longer exists.", failure = "Object ${action.objectId} no longer exists.")
                val scale = objectValue.scale * action.factor
                if (minOf(scale.x, scale.y, scale.z) < 0.05 || maxOf(scale.x, scale.y, scale.z) > 20.0) {
                    return ApplyResult("Requested scale would exceed workspace limits.", failure = "Requested scale would exceed workspace limits.")
                }
                val applied = command(WorkspaceCommand.ResizeObject(action.objectId, scale))
                if (applied.failure != null) applied else applied.copy(objectId = action.objectId, expectedVector = scale)
            }
            is SpatialAction.RotateObject -> {
                if (!before.hasCurrentCameraPose || cameraPose == null) {
                    return ApplyResult("Rotation requires a current TRACKING camera pose.", failure = "Rotation requires a current TRACKING camera pose.")
                }
                val objectValue = before.workspace.objects.firstOrNull { it.id == action.objectId }
                    ?: return ApplyResult("Object ${action.objectId} no longer exists.", failure = "Object ${action.objectId} no longer exists.")
                val worldForward = cameraPose.orientation.rotate(Vec3.UNIT_Z).normalized()
                val delta = Quaternion.fromAxisAngle(worldForward, action.degrees * Math.PI / 180.0)
                val next = objectValue.pose.copy(orientation = (delta * objectValue.pose.orientation).normalized())
                val applied = command(WorkspaceCommand.MoveObject(action.objectId, next))
                if (applied.failure != null) applied else applied.copy(
                    objectId = action.objectId,
                    expectedOrientation = next.orientation,
                )
            }
            is SpatialAction.SelectObject -> command(WorkspaceCommand.SelectObject(action.objectId)).copy(objectId = action.objectId)
            is SpatialAction.DeleteObject -> command(WorkspaceCommand.DeleteObject(action.objectId)).copy(objectId = action.objectId)
            SpatialAction.ClearWorkspace -> command(WorkspaceCommand.ClearWorkspace)
            else -> ApplyResult("Unsupported mutation action.", failure = "Unsupported mutation action.")
        }
    }

    private fun verify(
        action: SpatialAction,
        objectId: String?,
        expected: Vec3?,
        expectedOrientation: Quaternion?,
        after: SpatialAgentObservation,
    ): Boolean = when (action) {
        is SpatialAction.PlaceObject -> objectId != null && after.workspace.objects.any { it.id == objectId }
        is SpatialAction.OpenVirtualPanel -> objectId != null && after.workspace.objects.any {
            it.id == objectId && it.kind == SpatialObjectKind.VIRTUAL_SCREEN && it.panelContent == action.content
        }
        is SpatialAction.SetPanelSource -> after.workspace.objects.firstOrNull { it.id == objectId }?.panelSource == action.source
        is SpatialAction.TranslateObject -> after.workspace.objects.firstOrNull { it.id == objectId }?.pose?.position?.let { near(it, expected, 1e-6) } ?: false
        is SpatialAction.ResizeObject -> after.workspace.objects.firstOrNull { it.id == objectId }?.scale?.let { near(it, expected, 1e-6) } ?: false
        is SpatialAction.RotateObject -> after.workspace.objects.firstOrNull { it.id == objectId }?.pose?.orientation
            ?.let { actual -> expectedOrientation?.let { sameOrientation(actual, it) } ?: false } ?: false
        is SpatialAction.SelectObject -> after.workspace.selectedObjectId == action.objectId
        is SpatialAction.DeleteObject -> after.workspace.objects.none { it.id == action.objectId }
        SpatialAction.ClearWorkspace -> after.workspace.objects.isEmpty() && after.workspace.anchors.isEmpty()
        else -> true
    }

    private fun validateAction(action: SpatialAction): String? = when (action) {
        is SpatialAction.PlaceObject -> when {
            action.name.isBlank() || action.name.length > MAX_OBJECT_NAME_LENGTH -> "object name must contain 1..$MAX_OBJECT_NAME_LENGTH characters"
            !action.distance.isFinite() || action.distance !in MIN_PLACEMENT_DISTANCE..MAX_PLACEMENT_DISTANCE -> "placement distance is outside the supported arbitrary-unit range"
            !action.offsetX.isFinite() || !action.offsetY.isFinite() || abs(action.offsetX) > MAX_PLACEMENT_OFFSET || abs(action.offsetY) > MAX_PLACEMENT_OFFSET -> "placement offset is outside the supported range"
            else -> null
        }
        is SpatialAction.TranslateObject -> when {
            action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH -> "object id is invalid"
            !action.dx.isFinite() || !action.dy.isFinite() || !action.dz.isFinite() -> "translation must be finite"
            sqrt(action.dx * action.dx + action.dy * action.dy + action.dz * action.dz) > MAX_TRANSLATION_PER_ACTION -> "translation exceeds the per-action limit"
            else -> null
        }
        is SpatialAction.ResizeObject -> when {
            action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH -> "object id is invalid"
            !action.factor.isFinite() || action.factor !in MIN_RESIZE_FACTOR..MAX_RESIZE_FACTOR -> "resize factor is outside the supported range"
            else -> null
        }
        is SpatialAction.RotateObject -> when {
            action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH -> "object id is invalid"
            !action.degrees.isFinite() || abs(action.degrees) > MAX_ROTATION_DEGREES -> "rotation is outside the supported range"
            else -> null
        }
        is SpatialAction.OpenVirtualPanel -> {
            val source = action.source
            when {
                action.name.isBlank() || action.name.length > MAX_OBJECT_NAME_LENGTH -> "panel name must contain 1..$MAX_OBJECT_NAME_LENGTH characters"
                !action.distance.isFinite() || action.distance !in MIN_PLACEMENT_DISTANCE..MAX_PLACEMENT_DISTANCE -> "placement distance is outside the supported arbitrary-unit range"
                !action.offsetX.isFinite() || !action.offsetY.isFinite() || abs(action.offsetX) > MAX_PLACEMENT_OFFSET || abs(action.offsetY) > MAX_PLACEMENT_OFFSET -> "placement offset is outside the supported range"
                source != null && (source.isBlank() || source.length > MAX_PANEL_SOURCE_LENGTH || source.any { it == '\n' || it == '\r' }) -> "panel source is invalid"
                action.content != PanelContent.YOUTUBE && source != null -> "only YouTube panels may carry a source"
                else -> null
            }
        }
        is SpatialAction.SetPanelSource -> when {
            action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH -> "object id is invalid"
            action.source.isBlank() || action.source.length > MAX_PANEL_SOURCE_LENGTH || action.source.any { it == '\n' || it == '\r' } -> "panel source is invalid"
            else -> null
        }
        is SpatialAction.SelectObject -> if (action.objectId != null && (action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH)) "object id is invalid" else null
        is SpatialAction.DeleteObject -> if (action.objectId.isBlank() || action.objectId.length > MAX_ID_LENGTH) "object id is invalid" else null
        is SpatialAction.Say -> if (action.text.isBlank() || action.text.length > MAX_MESSAGE_LENGTH) "message is empty or too long" else null
        is SpatialAction.Remember -> if (action.note.isBlank() || action.note.length > MAX_MEMORY_NOTE_LENGTH) "memory note is empty or too long" else null
        is SpatialAction.AskUser -> if (action.question.isBlank() || action.question.length > MAX_MESSAGE_LENGTH) "question is empty or too long" else null
        is SpatialAction.Done -> if (action.summary.length > MAX_MESSAGE_LENGTH) "completion summary is too long" else null
        is SpatialAction.Fail -> if (action.reason.length > MAX_MESSAGE_LENGTH) "failure reason is too long" else null
        SpatialAction.ClearWorkspace, SpatialAction.QueryWorkspace -> null
    }

    private fun workspaceSummary(observation: SpatialAgentObservation): String {
        val objects = observation.workspace.objects
        if (objects.isEmpty()) return "The workspace is empty. Tracking is ${observation.trackingState.name.lowercase()}; map scale is ${observation.mapScaleStatus}."
        val names = objects.take(12).joinToString { "${it.name} (${it.kind.name.lowercase()}, id ${it.id})" }
        val remaining = if (objects.size > 12) " and ${objects.size - 12} more" else ""
        val selected = observation.workspace.selectedObjectId?.let { "; selected id $it" }.orEmpty()
        return "${objects.size} object(s): $names$remaining$selected. Tracking is ${observation.trackingState.name.lowercase()}; map scale is ${observation.mapScaleStatus}."
    }

    private fun hasExplicitMemoryIntent(task: String): Boolean {
        val text = task.lowercase()
        return listOf("remember", "save this note", "keep a note", "store this").any { it in text }
    }

    private fun historyTag(action: SpatialAction): String = when (action) {
        is SpatialAction.PlaceObject -> "${action.type}:${action.kind.name.lowercase()}"
        is SpatialAction.OpenVirtualPanel -> "${action.type}:${action.content.name.lowercase()}"
        is SpatialAction.SetPanelSource -> "${action.type}:${action.objectId}"
        is SpatialAction.TranslateObject -> "${action.type}:${action.objectId}"
        is SpatialAction.ResizeObject -> "${action.type}:${action.objectId}"
        is SpatialAction.RotateObject -> "${action.type}:${action.objectId}"
        is SpatialAction.DeleteObject -> "${action.type}:${action.objectId}"
        is SpatialAction.SelectObject -> "${action.type}:${action.objectId.orEmpty()}"
        else -> action.type
    }

    private fun addStep(
        steps: MutableList<SpatialAgentStep>,
        index: Int,
        action: SpatialAction,
        message: String,
        verified: Boolean,
        startedNs: Long,
    ) {
        val safeMessage = message.take(MAX_MESSAGE_LENGTH)
        steps += SpatialAgentStep(
            index = index + 1,
            actionName = action.type,
            message = safeMessage,
            verified = verified,
            elapsedMs = ((System.nanoTime() - startedNs).coerceAtLeast(0L) / 1_000_000L),
        )
        runCatching { onProgress("${action.type}: $safeMessage") }
    }

    private fun result(status: SpatialAgentRunStatus, message: String, steps: List<SpatialAgentStep>) =
        SpatialAgentRunResult(status, message.take(MAX_MESSAGE_LENGTH), provider.displayName, steps.toList())

    private fun isCancelled(cancellation: SpatialAgentCancellation): Boolean =
        cancellation.isCancelled() || Thread.currentThread().isInterrupted

    private fun safeError(error: Exception): String =
        "Spatial model request failed (${error.javaClass.simpleName}). Details were omitted to avoid exposing provider data or configuration."

    private fun near(actual: Vec3, expected: Vec3?, tolerance: Double): Boolean =
        expected != null && actual.distanceTo(expected) <= tolerance

    private fun sameOrientation(actual: Quaternion, expected: Quaternion): Boolean =
        listOf(Vec3.UNIT_X, Vec3.UNIT_Y, Vec3.UNIT_Z).all { axis ->
            actual.rotate(axis).distanceTo(expected.rotate(axis)) <= 1e-6
        }

    private companion object {
        const val MAX_TASK_LENGTH = 2_000
        const val MAX_HISTORY = 8
        const val MAX_HISTORY_ENTRY_LENGTH = 300
        const val MAX_MESSAGE_LENGTH = 500
        const val MAX_OBJECT_NAME_LENGTH = 80
        const val MAX_PANEL_SOURCE_LENGTH = SpatialObject.MAX_PANEL_SOURCE_LENGTH
        const val MAX_ID_LENGTH = 96
        const val MAX_MEMORY_NOTE_LENGTH = 500
        const val MIN_PLACEMENT_DISTANCE = 0.2
        const val MAX_PLACEMENT_DISTANCE = 4.0
        const val MAX_PLACEMENT_OFFSET = 2.0
        const val MAX_TRANSLATION_PER_ACTION = 2.0
        const val MIN_RESIZE_FACTOR = 0.25
        const val MAX_RESIZE_FACTOR = 4.0
        const val MAX_ROTATION_DEGREES = 180.0
    }
}

/** A local, deterministic provider useful without network credentials or spatial-data uploads. */
class RuleBasedSpatialModelProvider : SpatialModelProvider {
    override val displayName: String = "TIP local spatial assistant"

    override fun nextAction(request: SpatialAgentRequest, cancellation: SpatialAgentCancellation): SpatialAgentDecision {
        if (cancellation.isCancelled()) throw CancellationException("cancelled")
        val task = request.task.trim()
        val lower = task.lowercase()
        val obs = request.observation
        val previous = request.recentHistory.joinToString("\n").lowercase()

        if (hasMemoryIntent(lower)) {
            if (previous.contains("remember:")) return SpatialAgentDecision(SpatialAction.Done("Saved the requested note to local memory."))
            val note = task.substringAfterAny("remember", "save this note", "keep a note", "store this")
                .trim().trimStart(':', ' ', '"', '\'')
                .trimEnd('.', ' ', '"', '\'')
            return if (note.isBlank()) SpatialAgentDecision(SpatialAction.AskUser("What should I remember on this device?"))
            else SpatialAgentDecision(SpatialAction.Remember(note.take(500)))
        }

        if (lower.contains("clear workspace") || lower.contains("delete all") || lower.contains("remove all objects")) {
            return if (previous.contains("clear_workspace")) SpatialAgentDecision(SpatialAction.Done("The workspace is already clear."))
            else SpatialAgentDecision(SpatialAction.ClearWorkspace)
        }

        val taskAsksForInventory = listOf("what is in", "what's in", "list objects", "show objects", "describe the scene", "what objects").any { it in lower }
        if (taskAsksForInventory) {
            return if (previous.contains("query_workspace")) SpatialAgentDecision(SpatialAction.Done("Workspace status reported."))
            else SpatialAgentDecision(SpatialAction.QueryWorkspace)
        }

        // Virtual panels first: these phrases must not fall through to plain cube/panel placement.
        val mentionsCalculator = "calculator" in lower
        val mentionsYouTube = "youtube" in lower || "you tube" in lower
        val mentionsVirtualScreen = "virtual screen" in lower || "virtual panel" in lower ||
            "on the screen" in lower || "on screen" in lower
        if (mentionsCalculator) {
            return if (previous.contains("open_virtual_panel:calculator")) {
                SpatialAgentDecision(SpatialAction.Done("The virtual calculator panel is already open."))
            } else {
                SpatialAgentDecision(
                    SpatialAction.OpenVirtualPanel(PanelContent.CALCULATOR, "Calculator"),
                    "Opening the virtual calculator panel in the tracked scene.",
                )
            }
        }
        if (mentionsYouTube || (mentionsVirtualScreen && VoiceCommandRouter.extractYoutubeQuery(task) != null)) {
            val source = VoiceCommandRouter.extractYoutubeQuery(task)
            val existingYouTubePanel = obs.workspace.objects.firstOrNull { it.panelContent == PanelContent.YOUTUBE }
            val selected = obs.workspace.objects.firstOrNull { it.id == obs.workspace.selectedObjectId }
            val targetPanel = if (selected?.panelContent == PanelContent.YOUTUBE) selected else existingYouTubePanel
            if (targetPanel != null && source != null && targetPanel.panelSource != source &&
                !previous.contains("set_panel_source:${targetPanel.id}") &&
                !previous.contains("open_virtual_panel:youtube")
            ) {
                return SpatialAgentDecision(
                    SpatialAction.SetPanelSource(targetPanel.id, source),
                    "Playing '$source' on the virtual screen.",
                )
            }
            if (previous.contains("open_virtual_panel:youtube") || previous.contains("set_panel_source:")) {
                return SpatialAgentDecision(SpatialAction.Done("The virtual YouTube screen is playing."))
            }
            return SpatialAgentDecision(
                SpatialAction.OpenVirtualPanel(PanelContent.YOUTUBE, "YouTube screen", source),
                if (source != null) "Opening a virtual YouTube screen playing '$source'." else "Opening a virtual YouTube screen.",
            )
        }
        if (mentionsVirtualScreen) {
            return SpatialAgentDecision(
                SpatialAction.AskUser("Which virtual screen should I open: the calculator, or YouTube?"),
            )
        }

        val createIntent = listOf("add", "create", "place", "put", "make").any { word ->
            Regex("\\b$word\\b").containsMatchIn(lower)
        }
        val modificationIntent = listOf("bigger", "larger", "smaller", "resize", "move", "shift", "rotate", "delete", "remove", "select").any { it in lower }
        if (createIntent && !modificationIntent && ("cube" in lower || "box" in lower || "panel" in lower || "board" in lower)) {
            val requestedKinds = buildList {
                if ("cube" in lower || "box" in lower) add(SpatialObjectKind.CUBE)
                if ("panel" in lower || "board" in lower) add(SpatialObjectKind.PANEL)
            }
            val alreadyPlaced = Regex("place_object:(cube|panel)").findAll(previous).count()
            if (alreadyPlaced < requestedKinds.size) {
                val kind = requestedKinds[alreadyPlaced.coerceAtMost(requestedKinds.lastIndex)]
                val label = if (kind == SpatialObjectKind.CUBE) "Cube" else "Panel"
                return SpatialAgentDecision(
                    SpatialAction.PlaceObject(kind, label),
                    "Placing one $label ahead of the currently tracked camera in arbitrary map units.",
                )
            }
            return SpatialAgentDecision(SpatialAction.Done("Requested object placement is complete."))
        }

        val target = obs.workspace.objects.firstOrNull { it.id == obs.workspace.selectedObjectId }
            ?: findNamedObject(obs.workspace.objects, lower)
        val wantsDelete = "delete" in lower || "remove" in lower
        if (wantsDelete) {
            if (target == null) return SpatialAgentDecision(SpatialAction.AskUser("Select an object or name the object you want deleted."))
            return if (previous.contains("delete_object:${target.id}")) SpatialAgentDecision(SpatialAction.Done("The object is deleted."))
            else SpatialAgentDecision(SpatialAction.DeleteObject(target.id))
        }

        val wantsBigger = listOf("bigger", "larger", "increase size", "scale up").any { it in lower }
        val wantsSmaller = listOf("smaller", "reduce size", "scale down").any { it in lower }
        if (wantsBigger || wantsSmaller) {
            if (target == null) return SpatialAgentDecision(SpatialAction.AskUser("Select or name an object to resize."))
            if (previous.contains("resize_object:${target.id}")) return SpatialAgentDecision(SpatialAction.Done("The resize was applied."))
            return SpatialAgentDecision(SpatialAction.ResizeObject(target.id, if (wantsBigger) 1.25 else 0.8))
        }

        val rotateMatch = Regex("rotate(?:\\s+(?:it|the object))?(?:\\s+(-?\\d+(?:\\.\\d+)?))?", RegexOption.IGNORE_CASE).find(task)
        if (rotateMatch != null) {
            if (target == null) return SpatialAgentDecision(SpatialAction.AskUser("Select or name an object to rotate."))
            if (previous.contains("rotate_object:${target.id}")) return SpatialAgentDecision(SpatialAction.Done("The rotation was applied."))
            val degrees = rotateMatch.groupValues.getOrNull(1)?.toDoubleOrNull() ?: 15.0
            return SpatialAgentDecision(SpatialAction.RotateObject(target.id, degrees))
        }

        val direction = when {
            "left" in lower -> Vec3(-0.2, 0.0, 0.0)
            "right" in lower -> Vec3(0.2, 0.0, 0.0)
            "up" in lower || "higher" in lower -> Vec3(0.0, -0.2, 0.0)
            "down" in lower || "lower" in lower -> Vec3(0.0, 0.2, 0.0)
            "closer" in lower || "nearer" in lower -> Vec3(0.0, 0.0, -0.2)
            "farther" in lower || "further" in lower -> Vec3(0.0, 0.0, 0.2)
            else -> null
        }
        val wantsMove = "move" in lower || "shift" in lower || "drag" in lower
        if (wantsMove) {
            if (target == null) return SpatialAgentDecision(SpatialAction.AskUser("Select or name an object to move."))
            if (previous.contains("translate_object:${target.id}")) return SpatialAgentDecision(SpatialAction.Done("The object move was applied."))
            if (direction == null) return SpatialAgentDecision(SpatialAction.AskUser("Which direction should I move it: left, right, up, down, closer, or farther?"))
            return SpatialAgentDecision(SpatialAction.TranslateObject(target.id, direction.x, direction.y, direction.z))
        }

        val selectIntent = "select" in lower
        if (selectIntent) {
            if (target == null) return SpatialAgentDecision(SpatialAction.AskUser("Name an existing object to select."))
            if (obs.workspace.selectedObjectId == target.id) return SpatialAgentDecision(SpatialAction.Done("${target.name} is already selected."))
            return SpatialAgentDecision(SpatialAction.SelectObject(target.id))
        }

        if (lower in setOf("help", "what can you do", "hello", "hi", "hey")) {
            return if (previous.contains("say:")) SpatialAgentDecision(SpatialAction.Done("I answered with the available spatial commands."))
            else SpatialAgentDecision(SpatialAction.Say("I can place a cube or panel, open a virtual calculator or YouTube screen, move/resize/rotate/select objects, list the scene, and save a note locally. Placement needs active visual tracking; distances are arbitrary map units."))
        }
        return SpatialAgentDecision(
            SpatialAction.AskUser("I can place a cube or panel, open a virtual calculator or YouTube screen, manipulate a selected object, list the workspace, or remember a note on this device. What would you like me to do?"),
        )
    }

    private fun findNamedObject(objects: List<SpatialObject>, task: String): SpatialObject? =
        objects.firstOrNull { obj -> task.contains(obj.name.lowercase()) }
            ?: when {
                "calculator" in task -> objects.firstOrNull { it.panelContent == PanelContent.CALCULATOR }
                "youtube" in task -> objects.firstOrNull { it.panelContent == PanelContent.YOUTUBE }
                "virtual screen" in task || "virtual panel" in task || "screen" in task ->
                    objects.firstOrNull { it.kind == SpatialObjectKind.VIRTUAL_SCREEN }
                "cube" in task || "box" in task -> objects.firstOrNull { it.kind == SpatialObjectKind.CUBE }
                "panel" in task || "board" in task -> objects.firstOrNull { it.kind == SpatialObjectKind.PANEL }
                else -> null
            }

    private fun hasMemoryIntent(task: String): Boolean =
        listOf("remember", "save this note", "keep a note", "store this").any { it in task }

    private fun String.substringAfterAny(vararg delimiters: String): String {
        val match = delimiters.mapNotNull { delimiter ->
            val index = indexOf(delimiter, ignoreCase = true)
            if (index >= 0) index to delimiter.length else null
        }.minByOrNull { it.first } ?: return ""
        return substring(match.first + match.second)
    }

    private companion object { }
}
