import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    // AGP 9 compiles Kotlin itself ("built-in Kotlin"); org.jetbrains.kotlin.android must not be applied.
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Release signing is read from keystore.properties if present (your local builds + CI).
// When the file is absent (e.g. F-Droid's build server), the release build is left unsigned
// and F-Droid signs it. Never commit the keystore or this properties file.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(FileInputStream(keystorePropsFile))
}

// Robolectric normally downloads its Android runtime itself, with no retries, which fails when
// Maven Central rate-limits CI. Let Gradle fetch it instead: it retries and caches.
// Versions belong to the Robolectric release in use: Android 14 is what the tests' @Config(sdk = [34])
// runs on, Android 15 matches compileSdk. Separate configurations, or only the newest is kept.
val robolectricRuntimes = listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7").map {
    configurations.detachedConfiguration(
        dependencies.create("org.robolectric:android-all-instrumented:$it")
    ).apply { isTransitive = false }
}
val robolectricDir = layout.buildDirectory.dir("robolectric")
val copyRobolectricRuntime by tasks.registering(Sync::class) {
    from(robolectricRuntimes)
    into(robolectricDir)
}

android {
    namespace = "org.piarsenal.wallpaperd"
    // Compose 1.13 / core 1.19 / OkHttp 5 AARs require compiling against Android 17 minor release 37.1+.
    // compileSdk only exposes newer APIs; targetSdk (runtime behaviour) stays 35.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "org.piarsenal.wallpaperd"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps["storeFile"] as String)
                storePassword = keystoreProps["storePassword"] as String
                keyAlias = keystoreProps["keyAlias"] as String
                keyPassword = keystoreProps["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            if (keystorePropsFile.exists()) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Required for F-Droid reproducible builds: keeps a dependency hash blob out of the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.dependsOn(copyRobolectricRuntime)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.path)
        }
    }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.add("androidx.compose.foundation.layout.ExperimentalLayoutApi")
    }
}

// Names the built file "WallpaperD-<variant>.apk" (e.g. WallpaperD-debug.apk) instead of
// Gradle's default "app-debug.apk" — this is the name users see on GitHub Releases and inside
// the CI artifact zip.
androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            (output as? com.android.build.api.variant.impl.VariantOutputImpl)
                ?.outputFileName?.set("WallpaperD-${variant.name}.apk")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    // Compose + Material 3 (Material You / dynamic color)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Background scheduling — battery friendly, Doze-aware
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // Settings + cache index
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    // Networking + JSON
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    // Folder provider (SAF tree traversal)
    implementation("androidx.documentfile:documentfile:1.1.0")

    // Image loading for previews
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Unit tests (run on the JVM, no device needed)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")   // update robolectricRuntimes with it
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.work:work-testing:2.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
}
