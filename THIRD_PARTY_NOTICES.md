# Third-party notices

TIP's application/core source is maintained independently in this repository. The Android build resolves the following external components at build time; none is copied from CRADEL or Project-Life.

- **OpenCV Android (`org.opencv:opencv:4.10.0`)** — OpenCV project, Apache License 2.0. Used for ORB, essential-matrix/recoverPose, triangulation and PnP. The license text and upstream attribution are available at <https://github.com/opencv/opencv/blob/4.10.0/LICENSE>.
- **Gradle Wrapper** — Gradle, Apache License 2.0. Wrapper scripts/JAR are build tooling only; no Gradle runtime is bundled in the APK.
- **Android Gradle Plugin / Kotlin Gradle plugins / JUnit** — resolved from their public repositories according to the licenses shipped with their artifacts. They are build/test tools, not application runtime modules.
- **Android SDK / platform tools** — supplied by the developer's Android SDK installation; not vendored in this repository.

Before redistributing a binary, preserve the dependency notices required by the resolved AARs and verify the exact transitive dependency/license report for the chosen release build.
