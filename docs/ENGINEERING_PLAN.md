# TIP — engineering status and validation plan

Status date: 2026-12-15 (UTC)

## Repository and environment

- TIP is an independent Android spatial-computing prototype. This document records the current implementation and verification status without tying it to a branch name.
- This workspace has no JDK/`java`, system Gradle, Kotlin compiler, Android SDK/NDK, `adb`, emulator, or connected Android device. `./gradlew test :app:assembleDebug` was attempted and stopped before Gradle started because `JAVA_HOME` is unset and no `java` executable is available. No compilation, unit tests, APK build/install, or device validation has completed here.
- A Tree-sitter Kotlin syntax pass was used only as a limited source check. It reports `SpatialAgent.kt`, starting around the sealed `SpatialAction` declarations and cascading into `SpatialAgentObservation`. Isolated snippets show this grammar rejects some valid Kotlin class-member patterns, so this result is inconclusive. Only a Kotlin compiler/build can resolve it.
- CRADEL and Project-Life/HandTrace source were inspected read-only as references. TIP has no dependency on either application. The bundled MediaPipe model is an attributed binary copy from Project-Life; redistribution terms remain unverified (see `THIRD_PARTY_NOTICES.md`).

## Current implementation boundary

Included in this repository are Camera2 frame capture/capability reporting, runtime sensor diagnostics, OpenCV monocular visual odometry, a gyro orientation prior, shared camera-image/view transforms, an OpenGL ES camera/scene renderer, session-only cube/panel placement and manipulation, and a MediaPipe Hand Landmarker path that starts by default. There is no standalone hand on/off toggle; touch manipulation remains an independent fallback. MediaPipe GPU-first/CPU-fallback setup and device performance still need validation.

The Android-free `core/` module includes spatial/camera math, tracking state and pose history, workspace commands, a strict versioned spatial-action JSON parser, and a bounded provider-neutral observe–reason–act–verify agent. The Android UI includes a deterministic local assistant by default; optional HTTPS OpenAI-compatible chat-completions configuration; remote-context consent; per-action destructive approval with a 60-second timeout; cancellation; a built-in text keyboard; consent-gated Android speech recognition and separately consent-gated text-to-speech; and local persistent agent notes. The agent receives camera-pose context only when both the most recent camera frame and tracker update are no more than 500 ms old, and mutation steps re-observe before acting and verify afterward. Its workspace map and virtual objects remain session-only.

Remote-context sharing defaults off. If explicitly selected and consented, the configured provider receives task text, recent action history, structured workspace/tracking context (including coarse hand-tracking status and a camera pose only when fresh), and local notes. TIP does not send camera frames/video or raw hand landmarks. Optional API keys are stored encrypted with Android Keystore. The HTTP wire format has not been tested against a live compatible provider.

## Important technical limits and open risks

1. **Monocular scale and map quality:** two-view geometry fixes only arbitrary scale. Local PnP can use the current in-memory map but does not provide loop closure, persistent mapping, robust/global relocalization, or metric translation.
2. **Inertial translation:** gyroscope samples can inform orientation; accelerometer/linear-acceleration data is diagnostic and is not fused to estimate translation or metric scale. Do not call this validated metric VIO.
3. **Camera orientation/registration:** image/view math and tests cover right-angle rotation, center-crop, mirror, projection and inverse input mapping. They do not establish the real device's camera-buffer orientation, HAL behavior, SurfaceTexture matrix composition, upright framing, or overlay alignment. Validate the preview and both lenses on hardware.
4. **Default-on hand cost:** hand inference is not user-toggleable and must remain enabled by default. Its effect on CPU, heat, tracking throughput and usability is unknown until measured on the target tablet.
5. **Agent/provider:** safety boundaries and parser tests are authored but unrun. Endpoint interoperability, provider retention behavior, Android Keystore operation, speech-recognition/TTS engine behavior, and cancellation/lifecycle behavior are unverified on-device.
6. **Distribution:** the bundled model's redistribution terms remain unconfirmed.

## Build and test gates

1. On a machine with JDK 17, Android SDK Platform/Build Tools 35, run `./gradlew test :app:assembleDebug`; retain the complete output and tool versions. Resolve all compiler/test failures before considering a debug APK validated.
2. Run the existing JVM tests for math, coordinate transforms, tracking-state behavior, workspace validation, strict action parsing, and agent consent/approval/cancellation/verification; add focused coverage where gaps remain. Passing JVM tests does not validate Android APIs or camera alignment.
3. Install the APK on the target realme Pad 2 (RMP2204), grant camera access, and record the runtime camera/sensor capability report. Verify both lenses, all display rotations, preview registration, hand landmark alignment and lifecycle recovery.
4. Follow `HARDWARE_VALIDATION.md`; retain logs and evidence. Report camera, tracker and render rates separately, plus hand detector timings, CPU/thermal behavior, tracking-loss/recovery counts, and measured return-to-view reprojection error. Leave result fields blank until measured; do not substitute synthetic/emulator output.
5. Exercise the spatial agent locally first. Confirm that placement/translation refuse stale or non-`TRACKING` camera poses, deletes/clear require explicit approval, cancellation stops work, and success is reported only after verification. Test a remote endpoint only after configuring it and reviewing its data-retention terms; confirm the consent checkbox is off by default and reset when endpoint settings change.
