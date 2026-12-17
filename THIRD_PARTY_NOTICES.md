# Third-party notices

TIP's application/core source is maintained independently in this repository. The Android build resolves the following external components at build time.

- **OpenCV Android (`org.opencv:opencv:4.10.0`)** — OpenCV project, Apache License 2.0. Used for ORB, essential-matrix/recoverPose, triangulation and PnP. The license text and upstream attribution are available at <https://github.com/opencv/opencv/blob/4.10.0/LICENSE>.
- **MediaPipe Tasks Vision (`com.google.mediapipe:tasks-vision:0.10.14`)** — Google AI Edge MediaPipe. The upstream MediaPipe repository identifies its code as Apache-2.0: <https://github.com/google-ai-edge/mediapipe/blob/master/LICENSE>. Verify the resolved AAR's notices and transitive dependencies in the release artifact.
- **Gradle Wrapper** — Gradle, Apache License 2.0. Wrapper scripts/JAR are build tooling only; no Gradle runtime is bundled in the APK.
- **Android Gradle Plugin / Kotlin Gradle plugins / JUnit** — resolved from their public repositories according to the licenses shipped with their artifacts. They are build/test tools, not application runtime modules.
- **Android SDK / platform tools** — supplied by the developer's Android SDK installation; not vendored in this repository.

## Bundled hand-landmarker model: provenance and unresolved license

`app/src/main/assets/hand_landmarker.task` (7,819,105 bytes; SHA-256 `fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1`) is a byte-for-byte copy of `Panelv4/Project-Life` (`app/src/main/assets/hand_landmarker.task`) at commit `d54b7c9a069151a436260af50d7eacecf2ef3561` ([source path](https://github.com/Panelv4/Project-Life/tree/d54b7c9a069151a436260af50d7eacecf2ef3561/app/src/main/assets/hand_landmarker.task)). Project-Life's README identifies it as a MediaPipe hand-landmarker model and says it is used under its respective license, but the checked-out Project-Life repository has no `LICENSE` file and the model archive contains no separate license notice. The standalone model's redistribution terms have **not** been independently verified here; the MediaPipe source-code license alone is not treated as proof of the model license.

The model is included for this prototype integration, not as a claim that its redistribution rights are settled. Before publishing or distributing TIP's source or APK, confirm the model's applicable terms with its original model publisher or replace it with an artifact whose license and required notices are verified. No Project-Life application source code was copied.

Before redistributing a binary, preserve the dependency notices required by the resolved AARs and verify the exact transitive dependency/license report for the chosen release build.
