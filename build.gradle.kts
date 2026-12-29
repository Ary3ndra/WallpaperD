// Root build file. Plugin versions declared here, applied in :app.
plugins {
    id("com.android.application") version "9.5.3" apply false
    // Not applied anywhere (AGP 9 has built-in Kotlin); declared only to pin the Kotlin compiler version to
    // the compose/serialization plugins and KSP below instead of the older one AGP ships with.
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.15" apply false
}
