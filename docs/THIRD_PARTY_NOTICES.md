# FP-03 Direct dependency provenance

Initial development dependencies only. Full transitive license/notice and vulnerability audit is a required release gate, not claimed completed here.
- Gradle wrapper (official v8.13.0 scripts/JAR): Apache License 2.0, https://github.com/gradle/gradle/tree/v8.13.0 (original wrapper script notices retained; official JAR SHA-256 checked in CI).
- Android Gradle Plugin, AndroidX activity/lifecycle/Compose/Test: Apache License 2.0, https://developer.android.com/jetpack/androidx and https://github.com/androidx/androidx.
- Kotlin Gradle/Compose plugins: Apache License 2.0, https://github.com/JetBrains/kotlin.
- JUnit 4: Eclipse Public License 1.0, https://github.com/junit-team/junit4.
- CI dependency graph evidence: debugRuntimeClasspath report. Verify all transitive licenses and applicable notices before shipping. No project-wide license grant is inferred from this file.
