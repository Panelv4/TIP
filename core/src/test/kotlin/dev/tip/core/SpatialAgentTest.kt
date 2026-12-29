package dev.tip.core

import dev.tip.core.agent.InMemorySpatialAgentMemory
import dev.tip.core.agent.RuleBasedSpatialModelProvider
import dev.tip.core.agent.SpatialAction
import dev.tip.core.agent.SpatialActionParseResult
import dev.tip.core.agent.SpatialActionParser
import dev.tip.core.agent.SpatialAgent
import dev.tip.core.agent.SpatialAgentApproval
import dev.tip.core.agent.SpatialAgentCancellation
import dev.tip.core.agent.SpatialAgentCancellationToken
import dev.tip.core.agent.SpatialAgentConfig
import dev.tip.core.agent.SpatialAgentDecision
import dev.tip.core.agent.SpatialAgentObservation
import dev.tip.core.agent.SpatialAgentRunStatus
import dev.tip.core.agent.SpatialModelProvider
import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.PanelContent
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SpatialAgentTest {
    @Test
    fun strictParserAcceptsOnlyVersionedTypedActions() {
        val parsed = SpatialActionParser.parse(
            """{"version":1,"action":"place_object","arguments":{"kind":"cube","name":"Desk block","distance":1.2,"offset_x":0.1},"message":"Placing it."}""",
        )
        assertTrue(parsed is SpatialActionParseResult.Accepted)
        val decision = (parsed as SpatialActionParseResult.Accepted).decision
        assertEquals(
            SpatialAction.PlaceObject(SpatialObjectKind.CUBE, "Desk block", 1.2, 0.1, 0.0),
            decision.action,
        )
        assertEquals("Placing it.", decision.message)
    }

    @Test
    fun strictParserRejectsUnknownFieldsCodeAndTrailingText() {
        val invalidReplies = listOf(
            """{"version":1,"action":"place_object","arguments":{"kind":"cube","name":"x","script":"touch /system"}}""",
            """{"version":1,"action":"run_code","arguments":{"code":"anything"}}""",
            """{"version":1,"action":"clear_workspace","arguments":{}} trailing""",
            "```json\n{\"version\":1,\"action\":\"query_workspace\",\"arguments\":{}}\n```",
            """{"version":1,"version":1,"action":"query_workspace","arguments":{}}""",
        )
        invalidReplies.forEach { reply ->
            assertTrue("should reject $reply", SpatialActionParser.parse(reply) is SpatialActionParseResult.Rejected)
        }
    }

    @Test
    fun strictParserRejectsBadTypesUnsupportedRangesAndNonFiniteNumbers() {
        val invalidReplies = listOf(
            """{"version":1,"action":"place_object","arguments":{"kind":"cube","name":"x","distance":"2"}}""",
            """{"version":1,"action":"place_object","arguments":{"kind":"cube","name":"x","distance":99}}""",
            """{"version":1,"action":"translate_object","arguments":{"object_id":"a","dx":1e999,"dy":0,"dz":0}}""",
            """{"version":2,"action":"query_workspace","arguments":{}}""",
            """{"version":1,"action":"query_workspace","arguments":{"include_camera_frame":true}}""",
            """{"version":1,"action":"select_object","arguments":{"object_id":false}}""",
        )
        invalidReplies.forEach { reply ->
            assertTrue("should reject $reply", SpatialActionParser.parse(reply) is SpatialActionParseResult.Rejected)
        }
    }

    @Test
    fun strictParserAcceptsVirtualPanelActionsAndRejectsBadOnes() {
        val open = SpatialActionParser.parse(
            """{"version":1,"action":"open_virtual_panel","arguments":{"content":"youtube","source":"lo-fi beats"}}""",
        )
        assertTrue(open is SpatialActionParseResult.Accepted)
        assertEquals(
            SpatialAction.OpenVirtualPanel(PanelContent.YOUTUBE, "YouTube screen", "lo-fi beats"),
            (open as SpatialActionParseResult.Accepted).decision.action,
        )

        val setSource = SpatialActionParser.parse(
            """{"version":1,"action":"set_panel_source","arguments":{"object_id":"panel-1","source":"jazz mix"}}""",
        )
        assertTrue(setSource is SpatialActionParseResult.Accepted)
        assertEquals(
            SpatialAction.SetPanelSource("panel-1", "jazz mix"),
            (setSource as SpatialActionParseResult.Accepted).decision.action,
        )

        val invalidReplies = listOf(
            """{"version":1,"action":"open_virtual_panel","arguments":{"content":"browser","source":"https://example.com"}}""",
            """{"version":1,"action":"open_virtual_panel","arguments":{"content":"calculator","source":"2+2"}}""",
            """{"version":1,"action":"open_virtual_panel","arguments":{"content":"youtube","url":"https://example.com"}}""",
            """{"version":1,"action":"open_virtual_panel","arguments":{"content":"youtube","source":""}}""",
            """{"version":1,"action":"set_panel_source","arguments":{"object_id":"panel-1"}}""",
            """{"version":1,"action":"place_object","arguments":{"kind":"virtual_screen","name":"screen"}}""",
        )
        invalidReplies.forEach { reply ->
            assertTrue("should reject $reply", SpatialActionParser.parse(reply) is SpatialActionParseResult.Rejected)
        }
    }

    @Test
    fun localAgentOpensVirtualCalculatorPanel() {
        val workspace = WorkspaceState()
        val pose = RigidPose(Vec3(1.0, 2.0, -3.0), Quaternion.IDENTITY)
        val agent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, pose) },
            memory = InMemorySpatialAgentMemory(),
        )

        val result = agent.run("open a virtual calculator", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.COMPLETED, result.status)
        assertEquals(1, result.verifiedActionCount)
        val panel = workspace.snapshot().objects.single()
        assertEquals(SpatialObjectKind.VIRTUAL_SCREEN, panel.kind)
        assertEquals(PanelContent.CALCULATOR, panel.panelContent)
        assertEquals(null, panel.panelSource)
    }

    @Test
    fun localAgentPlaysYouTubeQueryOnVirtualScreenAndCanChangeSource() {
        val workspace = WorkspaceState()
        val pose = RigidPose(Vec3(1.0, 2.0, -3.0), Quaternion.IDENTITY)
        val agent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, pose) },
            memory = InMemorySpatialAgentMemory(),
        )

        val first = agent.run("play lo-fi beats on youtube", SpatialAgentCancellationToken())
        assertEquals(SpatialAgentRunStatus.COMPLETED, first.status)
        val panel = workspace.snapshot().objects.single()
        assertEquals(PanelContent.YOUTUBE, panel.panelContent)
        assertEquals("lo-fi beats", panel.panelSource)

        val secondAgent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, pose) },
            memory = InMemorySpatialAgentMemory(),
        )
        val second = secondAgent.run("play jazz mix on youtube", SpatialAgentCancellationToken())
        assertEquals(SpatialAgentRunStatus.COMPLETED, second.status)
        assertEquals(1, workspace.snapshot().objects.size)
        assertEquals("jazz mix", workspace.snapshot().objects.single().panelSource)
    }

    @Test
    fun localAgentPlacesRequestedObjectsAndVerifiesWorkspaceChanges() {
        val workspace = WorkspaceState()
        val pose = RigidPose(Vec3(1.0, 2.0, -3.0), Quaternion.IDENTITY)
        val agent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, pose) },
            memory = InMemorySpatialAgentMemory(),
        )

        val result = agent.run("Add a cube and a panel", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.COMPLETED, result.status)
        assertEquals(2, result.verifiedActionCount)
        val objects = workspace.snapshot().objects
        assertEquals(2, objects.size)
        assertEquals(setOf(SpatialObjectKind.CUBE, SpatialObjectKind.PANEL), objects.map { it.kind }.toSet())
        objects.forEach { obj ->
            assertEquals(pose.transformPoint(Vec3(0.0, 0.0, 0.9)), obj.pose.position)
        }
    }

    @Test
    fun localAgentRefusesPlacementWithoutAValidTrackingPose() {
        val workspace = WorkspaceState()
        val agent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, cameraPose = null, tracking = TrackingState.LOST) },
            memory = InMemorySpatialAgentMemory(),
        )

        val result = agent.run("Place a cube", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.FAILED, result.status)
        assertTrue(result.message.contains("TRACKING"))
        assertTrue(workspace.snapshot().objects.isEmpty())
    }

    @Test
    fun providerReplyAfterRunDeadlineIsNotApplied() {
        val workspace = WorkspaceState()
        val slowProvider = object : SpatialModelProvider {
            override val displayName = "slow test provider"
            override fun nextAction(
                request: dev.tip.core.agent.SpatialAgentRequest,
                cancellation: SpatialAgentCancellation,
            ): SpatialAgentDecision {
                Thread.sleep(1_100L)
                return SpatialAgentDecision(SpatialAction.PlaceObject(SpatialObjectKind.CUBE, "Late cube"))
            }
        }
        val agent = SpatialAgent(
            provider = slowProvider,
            workspace = workspace,
            observe = { observation(workspace, RigidPose.IDENTITY) },
            memory = InMemorySpatialAgentMemory(),
            config = SpatialAgentConfig(maxRuntimeMs = 1_000L),
        )

        val result = agent.run("Place a cube", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.LIMIT_REACHED, result.status)
        assertTrue(workspace.snapshot().objects.isEmpty())
    }

    @Test
    fun actionIsNotAppliedWhenFreshObservationExceedsRunDeadline() {
        val workspace = WorkspaceState()
        val observations = AtomicInteger()
        val agent = SpatialAgent(
            provider = FixedProvider(SpatialAction.PlaceObject(SpatialObjectKind.CUBE, "Too late")),
            workspace = workspace,
            observe = {
                if (observations.incrementAndGet() == 2) Thread.sleep(1_100L)
                observation(workspace, RigidPose.IDENTITY)
            },
            memory = InMemorySpatialAgentMemory(),
            config = SpatialAgentConfig(maxRuntimeMs = 1_000L),
        )

        val result = agent.run("Place a cube", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.LIMIT_REACHED, result.status)
        assertTrue(workspace.snapshot().objects.isEmpty())
    }

    @Test
    fun externalProviderIsNotCalledUnlessSpatialContextConsentWasConfigured() {
        val workspace = WorkspaceState()
        val calls = AtomicInteger()
        val provider = object : SpatialModelProvider {
            override val displayName = "test remote"
            override val requiresRemoteSpatialConsent = true
            override fun nextAction(request: dev.tip.core.agent.SpatialAgentRequest, cancellation: SpatialAgentCancellation): SpatialAgentDecision {
                calls.incrementAndGet()
                return SpatialAgentDecision(SpatialAction.Done("unexpected"))
            }
        }
        val agent = SpatialAgent(
            provider = provider,
            workspace = workspace,
            observe = { observation(workspace, RigidPose.IDENTITY) },
            memory = InMemorySpatialAgentMemory(),
            config = SpatialAgentConfig(allowRemoteSpatialContext = false),
        )

        val result = agent.run("List the workspace", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.FAILED, result.status)
        assertEquals(0, calls.get())
    }

    @Test
    fun destructiveActionIsNeverExecutedWithoutApproval() {
        val workspace = WorkspaceState()
        val original = workspace.createObject(
            kind = SpatialObjectKind.CUBE,
            pose = RigidPose.IDENTITY.copy(position = Vec3(0.0, 0.0, 1.0)),
            createdAtNs = 10L,
        )!!
        val provider = FixedProvider(SpatialAction.DeleteObject(original.id))
        val agent = SpatialAgent(
            provider = provider,
            workspace = workspace,
            observe = { observation(workspace, cameraPose = null, tracking = TrackingState.WAITING_FOR_CAMERA) },
            memory = InMemorySpatialAgentMemory(),
            approval = SpatialAgentApproval { _, _ -> false },
        )

        val result = agent.run("Delete the selected object", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.NEEDS_APPROVAL, result.status)
        assertNotNull(workspace.snapshot().objects.firstOrNull { it.id == original.id })
    }

    @Test
    fun approvalCallbackFailureFailsClosedWithoutDeletingTheObject() {
        val workspace = WorkspaceState()
        val original = workspace.createObject(
            kind = SpatialObjectKind.CUBE,
            pose = RigidPose.IDENTITY.copy(position = Vec3(0.0, 0.0, 1.0)),
            createdAtNs = 10L,
        )!!
        val agent = SpatialAgent(
            provider = FixedProvider(SpatialAction.DeleteObject(original.id)),
            workspace = workspace,
            observe = { observation(workspace, cameraPose = null, tracking = TrackingState.WAITING_FOR_CAMERA) },
            memory = InMemorySpatialAgentMemory(),
            approval = SpatialAgentApproval { _, _ -> error("approval UI unavailable") },
        )

        val result = agent.run("Delete the cube", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.NEEDS_APPROVAL, result.status)
        assertTrue(workspace.snapshot().objects.any { it.id == original.id })
    }

    @Test
    fun approvedRotationIsVerifiedByItsRotatedBasis() {
        val workspace = WorkspaceState()
        val initial = workspace.createObject(
            kind = SpatialObjectKind.PANEL,
            pose = RigidPose.IDENTITY.copy(position = Vec3(0.0, 0.0, 1.0)),
            createdAtNs = 10L,
        )!!
        val cameraPose = RigidPose(Vec3.ZERO, Quaternion.fromAxisAngle(Vec3.UNIT_Y, 0.3))
        val agent = SpatialAgent(
            provider = SequenceProvider(
                SpatialAction.RotateObject(initial.id, 42.0),
                SpatialAction.Done("Rotation verified."),
            ),
            workspace = workspace,
            observe = { observation(workspace, cameraPose) },
            memory = InMemorySpatialAgentMemory(),
        )

        val result = agent.run("Rotate the selected panel", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.COMPLETED, result.status)
        assertTrue(result.steps.first().verified)
        val updated = workspace.snapshot().objects.single()
        assertTrue(
            listOf(Vec3.UNIT_X, Vec3.UNIT_Y, Vec3.UNIT_Z).any { axis ->
                updated.pose.orientation.rotate(axis).distanceTo(initial.pose.orientation.rotate(axis)) > 1e-3
            },
        )
    }

    @Test
    fun translationIsAppliedInTheCurrentOpticalFrameAndVerified() {
        val workspace = WorkspaceState()
        val objectPose = RigidPose(Vec3(0.0, 0.0, 1.0), Quaternion.IDENTITY)
        val obj = workspace.createObject(SpatialObjectKind.CUBE, objectPose, 10L)!!
        val initialCameraPose = RigidPose(Vec3.ZERO, Quaternion.IDENTITY)
        val currentCameraPose = RigidPose(Vec3(2.0, 3.0, 4.0), Quaternion.fromAxisAngle(Vec3.UNIT_Z, Math.PI / 2.0))
        val observationCount = AtomicInteger()
        val provider = SequenceProvider(
            SpatialAction.TranslateObject(obj.id, 0.2, 0.0, 0.0),
            SpatialAction.Done("Moved."),
        )
        val agent = SpatialAgent(
            provider = provider,
            workspace = workspace,
            observe = {
                val count = observationCount.incrementAndGet()
                observation(workspace, if (count == 1) initialCameraPose else currentCameraPose)
            },
            memory = InMemorySpatialAgentMemory(),
        )

        val result = agent.run("Move the selected cube to the right", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.COMPLETED, result.status)
        assertTrue(result.steps.first().verified)
        assertTrue("the workspace should be re-observed before and after mutation", observationCount.get() >= 4)
        val expected = objectPose.position + currentCameraPose.orientation.rotate(Vec3(0.2, 0.0, 0.0))
        assertEquals(expected, workspace.snapshot().objects.first().pose.position)
    }

    @Test
    fun repeatedUnchangedActionsAreStoppedAndCancellationIsObserved() {
        val workspace = WorkspaceState()
        val repeated = FixedProvider(SpatialAction.Say("Still here"))
        val loopAgent = SpatialAgent(
            provider = repeated,
            workspace = workspace,
            observe = { observation(workspace, RigidPose.IDENTITY) },
            memory = InMemorySpatialAgentMemory(),
        )
        val loopResult = loopAgent.run("Say hello", SpatialAgentCancellationToken())
        assertEquals(SpatialAgentRunStatus.FAILED, loopResult.status)
        assertTrue(loopResult.message.contains("repeated action loop"))

        val token = SpatialAgentCancellationToken()
        val cancelProvider = object : SpatialModelProvider {
            override val displayName = "cancelling test"
            override fun nextAction(request: dev.tip.core.agent.SpatialAgentRequest, cancellation: SpatialAgentCancellation): SpatialAgentDecision {
                token.cancel()
                return SpatialAgentDecision(SpatialAction.Done("not acted"))
            }
        }
        val cancelAgent = SpatialAgent(
            provider = cancelProvider,
            workspace = workspace,
            observe = { observation(workspace, RigidPose.IDENTITY) },
            memory = InMemorySpatialAgentMemory(),
        )
        assertEquals(SpatialAgentRunStatus.CANCELLED, cancelAgent.run("Stop", token).status)
    }

    @Test
    fun localMemoryOnlyChangesForExplicitRememberIntent() {
        val workspace = WorkspaceState()
        val memory = InMemorySpatialAgentMemory()
        val agent = SpatialAgent(
            provider = RuleBasedSpatialModelProvider(),
            workspace = workspace,
            observe = { observation(workspace, RigidPose.IDENTITY) },
            memory = memory,
        )

        val result = agent.run("Remember that my workbench is near the window", SpatialAgentCancellationToken())

        assertEquals(SpatialAgentRunStatus.COMPLETED, result.status)
        assertEquals(1, memory.notes().size)
        assertTrue(memory.notes().single().contains("workbench"))
    }

    private fun observation(
        workspace: WorkspaceState,
        cameraPose: RigidPose?,
        tracking: TrackingState = TrackingState.TRACKING,
    ) = SpatialAgentObservation(
        trackingState = tracking,
        trackingConfidence = if (tracking == TrackingState.TRACKING) 0.8 else 0.0,
        cameraPose = cameraPose,
        handTrackingState = "TRACKING",
        workspace = workspace.snapshot(),
    )

    private class FixedProvider(private val action: SpatialAction) : SpatialModelProvider {
        override val displayName: String = "fixed test provider"
        override fun nextAction(request: dev.tip.core.agent.SpatialAgentRequest, cancellation: SpatialAgentCancellation) =
            SpatialAgentDecision(action)
    }

    private class SequenceProvider(vararg actions: SpatialAction) : SpatialModelProvider {
        override val displayName: String = "sequence test provider"
        private val queue = ArrayDeque(actions.toList())
        override fun nextAction(request: dev.tip.core.agent.SpatialAgentRequest, cancellation: SpatialAgentCancellation) =
            SpatialAgentDecision(queue.removeFirstOrNull() ?: SpatialAction.Done("Done."))
    }
}
