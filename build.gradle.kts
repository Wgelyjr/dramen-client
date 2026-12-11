// Native Kotlin client for Lost City 377 — see docs/android-client-plan.md.
// :app holds the Android shell only; ported game logic will live in :core
// (plan K9) and must not be placed in shell code.
plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
