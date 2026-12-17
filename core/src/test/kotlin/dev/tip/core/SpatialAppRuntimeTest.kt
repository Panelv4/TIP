package dev.tip.core

import dev.tip.core.apps.CalculatorSpatialApp
import dev.tip.core.apps.FileSpatialAppAuditStore
import dev.tip.core.apps.FileSpatialAppStore
import dev.tip.core.apps.InMemorySpatialAppAuditStore
import dev.tip.core.apps.InMemorySpatialAppStore
import dev.tip.core.apps.SafeArithmeticEvaluator
import dev.tip.core.apps.SafeLocalSpatialCapabilityAuthorizer
import dev.tip.core.apps.SpatialAppDecision
import dev.tip.core.apps.SpatialAppInputEvent
import dev.tip.core.apps.SpatialAppRuntime
import dev.tip.core.apps.SpatialAppSpec
import dev.tip.core.apps.SpatialAppSpecValidator
import dev.tip.core.apps.SpatialCapability
import dev.tip.core.apps.SpatialCapabilityAuthorizer
import dev.tip.core.apps.SpatialInputSource
import dev.tip.core.apps.SpatialKeyboardController
import dev.tip.core.apps.SpatialKeyboardKey
import dev.tip.core.apps.SpatialUiBounds
import dev.tip.core.apps.SpatialUiComponent
import dev.tip.core.apps.SpatialUiComponentType
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpatialAppRuntimeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun calculatorExecutesOnlyValidatedActionsAgainstItsOwnState() {
        val runtime = SpatialAppRuntime(newInstanceId = { "calc-1" })
        val created = runtime.createInstance(CalculatorSpatialApp.spec())
        assertTrue(created.message, created.accepted)
        val app = created.instance!!

        // 12 / 3 = 4, using declarative key actions rather than generated executable code.
        listOf("key_2_0", "key_2_1", "key_0_3", "key_2_2", "key_4_3").forEach { id ->
            val result = activate(runtime, app.instanceId, app.spec, id)
            assertTrue("$id: ${result.message}", result.accepted)
        }
        assertEquals("12/3", runtime.instance(app.instanceId)!!.state["expression"])
        assertEquals("4", runtime.instance(app.instanceId)!!.state["result"])
        assertEquals("", runtime.instance(app.instanceId)!!.state["error"])

        val audit = runtime.recentAudit()
        assertTrue(audit.any { it.event == "activate" && it.decision == SpatialAppDecision.ALLOWED })
    }

    @Test
    fun activationRequiresMatchingHitTargetAndAuthorizedInputSource() {
        val runtime = SpatialAppRuntime(newInstanceId = { "calc-2" })
        val app = runtime.createInstance(CalculatorSpatialApp.spec()).instance!!
        val equals = app.spec.components.first { it.id == "key_4_3" }
        val wrongTarget = SpatialAppInputEvent.Activate(
            expectedComponentId = "key_4_3",
            normalizedX = equals.bounds.x + equals.bounds.width / 2,
            normalizedY = equals.bounds.y + equals.bounds.height / 2,
            source = SpatialInputSource.TOUCH,
        )
        assertFalse(runtime.dispatch(app.instanceId, wrongTarget).accepted)
        assertEquals("", runtime.instance(app.instanceId)!!.state["expression"])

        val handOnly = app.spec.components.first { it.id == "key_2_0" }
        val wrongSource = SpatialAppInputEvent.Activate(
            expectedComponentId = handOnly.id,
            normalizedX = handOnly.bounds.x + handOnly.bounds.width / 2,
            normalizedY = handOnly.bounds.y + handOnly.bounds.height / 2,
            source = SpatialInputSource.VOICE,
        )
        assertFalse(runtime.dispatch(app.instanceId, wrongSource).accepted)
        assertEquals("", runtime.instance(app.instanceId)!!.state["expression"])
        assertTrue(runtime.recentAudit().any { it.decision == SpatialAppDecision.REJECTED })
    }

    @Test
    fun textInputNeedsFocusDeclaredSourceAndCorrectDestination() {
        val runtime = SpatialAppRuntime(newInstanceId = { "calc-3" })
        val app = runtime.createInstance(CalculatorSpatialApp.spec()).instance!!
        val beforeFocus = runtime.dispatch(
            app.instanceId,
            SpatialAppInputEvent.TextInput("expression", "7", SpatialInputSource.TOUCH),
        )
        assertFalse(beforeFocus.accepted)

        val field = app.spec.components.first { it.id == "expression" }
        val focus = SpatialAppInputEvent.Activate(
            field.id,
            field.bounds.x + field.bounds.width / 2,
            field.bounds.y + field.bounds.height / 2,
            SpatialInputSource.HAND,
        )
        assertTrue(runtime.dispatch(app.instanceId, focus).accepted)
        assertTrue(runtime.dispatch(app.instanceId, SpatialAppInputEvent.TextInput("expression", "7", SpatialInputSource.HAND)).accepted)
        assertTrue(runtime.dispatch(app.instanceId, SpatialAppInputEvent.TextInput("expression", "😀", SpatialInputSource.HAND)).accepted)
        assertTrue(runtime.dispatch(app.instanceId, SpatialAppInputEvent.DeleteBackward("expression", SpatialInputSource.HAND)).accepted)
        assertFalse(runtime.dispatch(app.instanceId, SpatialAppInputEvent.TextInput("result", "9", SpatialInputSource.HAND)).accepted)
        assertEquals("7", runtime.instance(app.instanceId)!!.state["expression"])
        assertEquals("0", runtime.instance(app.instanceId)!!.state["result"])
    }

    @Test
    fun localKeyboardManagesModifiersEditingAndExactFocusDestination() {
        val runtime = SpatialAppRuntime(newInstanceId = { "keyboard-target" })
        val app = runtime.createInstance(CalculatorSpatialApp.spec()).instance!!
        val keyboard = SpatialKeyboardController(runtime)
        assertTrue(keyboard.bind(app.instanceId, "expression").accepted)
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Character("a")).accepted)
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Shift).accepted)
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Character("b")).accepted)
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.CapsLock).accepted)
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Character("c")).accepted)
        assertEquals("aBC", runtime.instance(app.instanceId)!!.state["expression"])
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Backspace).accepted)
        assertEquals("aB", runtime.instance(app.instanceId)!!.state["expression"])
        assertTrue(keyboard.dispatch(SpatialKeyboardKey.Enter).accepted)
        assertEquals("aB\n", runtime.instance(app.instanceId)!!.state["expression"])

        runtime.dispatch(app.instanceId, SpatialAppInputEvent.Focus(null, SpatialInputSource.TOUCH))
        val stale = keyboard.dispatch(SpatialKeyboardKey.Character("x"))
        assertFalse(stale.accepted)
        assertNull(keyboard.snapshot().destination)
        assertEquals("aB\n", runtime.instance(app.instanceId)!!.state["expression"])
    }

    @Test
    fun clearingStaleKeyboardFocusDoesNotClearANewlyFocusedField() {
        val base = CalculatorSpatialApp.spec()
        val alternate = SpatialUiComponent(
            id = "alternate",
            type = SpatialUiComponentType.TEXT_FIELD,
            bounds = SpatialUiBounds(0.05, 0.15, 0.90, 0.10),
            label = "Alternate",
            stateKey = "alternate",
            acceptedInputs = setOf(SpatialInputSource.TOUCH, SpatialInputSource.VIRTUAL_KEYBOARD),
        )
        val spec = base.copy(
            initialState = base.initialState + ("alternate" to ""),
            components = base.components + alternate,
        )
        val runtime = SpatialAppRuntime(newInstanceId = { "keyboard-focus-switch" })
        val app = runtime.createInstance(spec).instance!!
        val keyboard = SpatialKeyboardController(runtime)
        assertTrue(keyboard.bind(app.instanceId, "expression", SpatialInputSource.VIRTUAL_KEYBOARD).accepted)
        assertTrue(runtime.dispatch(
            app.instanceId,
            SpatialAppInputEvent.Focus("alternate", SpatialInputSource.TOUCH),
        ).accepted)

        assertTrue(keyboard.clearFocus().accepted)
        assertNull(keyboard.snapshot().destination)
        assertEquals("alternate", runtime.instance(app.instanceId)!!.focusedComponentId)
    }

    @Test
    fun deniedCapabilityLeavesInstancePendingUntilExplicitlyAuthorized() {
        val authorizer = MutableAuthorizer()
        val runtime = SpatialAppRuntime(
            authorizer = authorizer,
            newInstanceId = { "network-app" },
        )
        val spec = CalculatorSpatialApp.spec().copy(
            appId = "tip.network-demo",
            requiredCapabilities = CalculatorSpatialApp.spec().requiredCapabilities + SpatialCapability.NETWORK,
        )
        val created = runtime.createInstance(spec)
        assertTrue(created.accepted)
        assertEquals("PERMISSION_REQUIRED", created.instance!!.lifecycle.name)
        assertFalse(runtime.dispatch(created.instance!!.instanceId, SpatialAppInputEvent.Focus(null, SpatialInputSource.TOUCH)).accepted)

        authorizer.grant(spec.appId, SpatialCapability.NETWORK)
        val resumed = runtime.resumeInstance(created.instance!!.instanceId)
        assertTrue(resumed.message, resumed.accepted)
        assertEquals("ACTIVE", resumed.instance!!.lifecycle.name)
    }

    @Test
    fun runtimeBoundsSpatialAppInstanceCount() {
        var nextId = 0
        val runtime = SpatialAppRuntime(newInstanceId = { "bounded-${++nextId}" })
        repeat(16) {
            assertTrue(runtime.createInstance(CalculatorSpatialApp.spec()).accepted)
        }

        val overflow = runtime.createInstance(CalculatorSpatialApp.spec())
        assertFalse(overflow.accepted)
        assertTrue(overflow.message.contains("16"))
        assertEquals(16, runtime.snapshot().size)
    }

    @Test
    fun suspendResumeAndTerminateEnforceLifecycleAndRemoveSavedState() {
        val store = InMemorySpatialAppStore()
        val runtime = SpatialAppRuntime(appStore = store, newInstanceId = { "lifecycle-app" })
        val app = runtime.createInstance(CalculatorSpatialApp.spec()).instance!!
        assertEquals(1, store.loadAll().size)
        assertTrue(runtime.suspendInstance(app.instanceId).accepted)
        assertFalse(activate(runtime, app.instanceId, app.spec, "key_2_0").accepted)
        assertTrue(runtime.resumeInstance(app.instanceId).accepted)
        assertTrue(runtime.terminateInstance(app.instanceId).accepted)
        assertNull(runtime.instance(app.instanceId))
        assertTrue(store.loadAll().isEmpty())
        assertTrue(runtime.recentAudit().any { it.event == "terminate" && it.decision == SpatialAppDecision.ALLOWED })
    }

    @Test
    fun surfaceRevisionTracksVisualChangesButNotSpatialPlacement() {
        val runtime = SpatialAppRuntime(newInstanceId = { "surface-revisions" })
        val app = runtime.createInstance(CalculatorSpatialApp.spec()).instance!!
        val moved = runtime.moveInstance(
            app.instanceId,
            RigidPose(Vec3(0.0, 0.0, 1.0), RigidPose.IDENTITY.orientation),
        ).instance!!
        assertEquals(app.revision + 1, moved.revision)
        assertEquals(app.surfaceRevision, moved.surfaceRevision)

        val focused = runtime.dispatch(
            app.instanceId,
            SpatialAppInputEvent.Focus("expression", SpatialInputSource.TOUCH),
        ).instance!!
        assertEquals(moved.surfaceRevision + 1, focused.surfaceRevision)
        val typed = runtime.dispatch(
            app.instanceId,
            SpatialAppInputEvent.TextInput("expression", "4", SpatialInputSource.TOUCH),
        ).instance!!
        assertEquals(focused.surfaceRevision + 1, typed.surfaceRevision)
    }

    @Test
    fun onlyDeclaredCapabilitiesCanMoveOrResizeTheAppSurface() {
        val runtime = SpatialAppRuntime(newInstanceId = { "no-spatial-cap" })
        val spec = CalculatorSpatialApp.spec().copy(
            requiredCapabilities = CalculatorSpatialApp.spec().requiredCapabilities - SpatialCapability.SPATIAL_INTERACTION,
        )
        val app = runtime.createInstance(spec).instance!!
        assertFalse(runtime.moveInstance(app.instanceId, RigidPose(Vec3(0.0, 0.0, 1.0), RigidPose.IDENTITY.orientation)).accepted)
        assertFalse(runtime.resizeInstance(app.instanceId, 0.5, 0.6).accepted)
    }

    @Test
    fun secureFieldValuesAreExcludedFromPersistenceAndAudit() {
        val store = InMemorySpatialAppStore()
        val auditStore = InMemorySpatialAppAuditStore()
        val runtime = SpatialAppRuntime(appStore = store, auditStore = auditStore, newInstanceId = { "secure-app" })
        val spec = secureFieldSpec()
        val app = runtime.createInstance(spec).instance!!
        val focus = SpatialAppInputEvent.Focus("secret", SpatialInputSource.TOUCH)
        assertTrue(runtime.dispatch(app.instanceId, focus).accepted)
        assertTrue(runtime.dispatch(app.instanceId, SpatialAppInputEvent.TextInput("secret", "top-secret", SpatialInputSource.TOUCH)).accepted)
        assertEquals("top-secret", runtime.instance(app.instanceId)!!.state["secret"])

        val persisted = store.loadAll().single()
        assertEquals("", persisted.state["secret"])
        assertEquals("", persisted.spec.initialState["secret"])
        assertFalse(runtime.recentAudit().joinToString { it.detail }.contains("top-secret"))
        assertFalse(runtime.recentAudit().joinToString { it.event }.contains("top-secret"))
    }

    @Test
    fun secureFieldRejectsSystemInputAndSecureInitialValues() {
        val baseSpec = secureFieldSpec()
        val invalidSpec = baseSpec.copy(initialState = mapOf("secret" to "preloaded"))
        assertFalse(SpatialAppSpecValidator.validate(invalidSpec).valid)

        val imeField = baseSpec.components.single().copy(
            acceptedInputs = setOf(SpatialInputSource.TOUCH, SpatialInputSource.HAND, SpatialInputSource.SYSTEM_IME),
        )
        val imeSpec = baseSpec.copy(
            requiredCapabilities = baseSpec.requiredCapabilities + SpatialCapability.SYSTEM_IME,
            components = listOf(imeField),
        )
        val authorizer = SpatialCapabilityAuthorizer { appId, capability ->
            SafeLocalSpatialCapabilityAuthorizer.isGranted(appId, capability) || capability == SpatialCapability.SYSTEM_IME
        }
        val runtime = SpatialAppRuntime(authorizer = authorizer, newInstanceId = { "secure-check" })
        val app = runtime.createInstance(imeSpec).instance!!
        assertTrue(runtime.dispatch(app.instanceId, SpatialAppInputEvent.Focus("secret", SpatialInputSource.TOUCH)).accepted)
        val systemInput = runtime.dispatch(
            app.instanceId,
            SpatialAppInputEvent.TextInput("secret", "hidden", SpatialInputSource.SYSTEM_IME),
        )
        assertFalse(systemInput.accepted)
        assertEquals("", runtime.instance(app.instanceId)!!.state["secret"])
    }

    @Test
    fun restartRestoresStateSuspendedWithoutSpatialPlacementThenResumesExplicitly() {
        val directory = temporaryFolder.newFolder("spatial-runtime")
        val appStore = FileSpatialAppStore(File(directory, "apps.bin"))
        val auditStore = FileSpatialAppAuditStore(File(directory, "audit.bin"))
        val authorizer = SafeLocalSpatialCapabilityAuthorizer
        val firstRuntime = SpatialAppRuntime(
            appStore = appStore,
            authorizer = authorizer,
            auditStore = auditStore,
            newInstanceId = { "persistent-calculator" },
        )
        val app = firstRuntime.createInstance(CalculatorSpatialApp.spec()).instance!!
        assertTrue(firstRuntime.moveInstance(app.instanceId, RigidPose(Vec3(0.1, 0.2, 1.0), RigidPose.IDENTITY.orientation)).accepted)
        listOf("key_2_0", "key_2_1").forEach { assertTrue(activate(firstRuntime, app.instanceId, app.spec, it).accepted) }

        val restarted = SpatialAppRuntime(
            appStore = FileSpatialAppStore(File(directory, "apps.bin")),
            authorizer = authorizer,
            auditStore = FileSpatialAppAuditStore(File(directory, "audit.bin")),
        )
        val restored = restarted.instance(app.instanceId)!!
        assertEquals("SUSPENDED", restored.lifecycle.name)
        assertEquals("12", restored.state["expression"])
        assertNull(restored.placement)
        assertTrue(restarted.resumeInstance(app.instanceId).accepted)
        assertTrue(restarted.recentAudit().any { it.instanceId == app.instanceId && it.event == "activate" })
    }

    @Test
    fun fileStoreRoundTripsDeclarativeActionsAndBoundsCorruptData() {
        val file = File(temporaryFolder.newFolder("file-store"), "apps.bin")
        val store = FileSpatialAppStore(file)
        val persisted = dev.tip.core.apps.PersistedSpatialApp(
            "file-app",
            CalculatorSpatialApp.spec(),
            CalculatorSpatialApp.spec().initialState,
        )
        store.save(persisted)
        val read = FileSpatialAppStore(file).loadAll().single()
        assertEquals(persisted.instanceId, read.instanceId)
        assertEquals(persisted.spec.components, read.spec.components)
        assertEquals(persisted.state, read.state)

        file.writeBytes(byteArrayOf(1, 2, 3))
        var failed = false
        try {
            FileSpatialAppStore(file).loadAll()
        } catch (_: Exception) {
            failed = true
        }
        assertTrue("Corrupt file should fail closed", failed)
    }

    @Test
    fun arithmeticEvaluatorSupportsBoundedArithmeticAndRejectsCodeOrInvalidMath() {
        assertEquals("4", SafeArithmeticEvaluator.evaluate("12 / 3"))
        assertEquals("14", SafeArithmeticEvaluator.evaluate("2 + 3 * 4"))
        assertEquals("-0.5", SafeArithmeticEvaluator.evaluate("-(1 / 2)"))
        assertEquals("3", SafeArithmeticEvaluator.evaluate("1.5 + 1.5"))
        assertEquals("0.3", SafeArithmeticEvaluator.evaluate("0.1 + 0.2"))

        listOf("1 / 0", "2 ** 3", "1 +", "1;Runtime.exec()", "9999999999999999 * 9999999999999999").forEach { expression ->
            var failed = false
            try {
                SafeArithmeticEvaluator.evaluate(expression)
            } catch (_: IllegalArgumentException) {
                failed = true
            }
            assertTrue("Should reject: $expression", failed)
        }
    }

    private fun activate(
        runtime: SpatialAppRuntime,
        instanceId: String,
        spec: SpatialAppSpec,
        componentId: String,
    ) = activate(runtime, instanceId, spec.components.first { it.id == componentId })

    private fun activate(
        runtime: SpatialAppRuntime,
        instanceId: String,
        component: SpatialUiComponent,
    ) = runtime.dispatch(
        instanceId,
        SpatialAppInputEvent.Activate(
            expectedComponentId = component.id,
            normalizedX = component.bounds.x + component.bounds.width / 2,
            normalizedY = component.bounds.y + component.bounds.height / 2,
            source = SpatialInputSource.TOUCH,
        ),
    )

    private fun secureFieldSpec() = SpatialAppSpec(
        appId = "tip.secure-test",
        name = "Secure test",
        surfaceWidthUnits = 0.4,
        surfaceHeightUnits = 0.3,
        requiredCapabilities = setOf(
            SpatialCapability.LOCAL_UI,
            SpatialCapability.LOCAL_STATE,
            SpatialCapability.LOCAL_TEXT_INPUT,
        ),
        initialState = mapOf("secret" to ""),
        components = listOf(
            SpatialUiComponent(
                id = "secret",
                type = SpatialUiComponentType.TEXT_FIELD,
                bounds = SpatialUiBounds(0.1, 0.1, 0.8, 0.3),
                stateKey = "secret",
                acceptedInputs = setOf(SpatialInputSource.TOUCH, SpatialInputSource.HAND, SpatialInputSource.SYSTEM_IME),
                secure = true,
            ),
        ),
    )

    private class MutableAuthorizer : SpatialCapabilityAuthorizer {
        private val granted = mutableSetOf<Pair<String, SpatialCapability>>()
        private val safe = SafeLocalSpatialCapabilityAuthorizer

        fun grant(appId: String, capability: SpatialCapability) {
            granted += appId to capability
        }

        override fun isGranted(appId: String, capability: SpatialCapability): Boolean =
            safe.isGranted(appId, capability) || (appId to capability) in granted
    }
}
