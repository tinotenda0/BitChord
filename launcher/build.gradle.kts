plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/*
 * The home screen for the family's Google TVs, in the TV app's design language.
 * It is its own small app, not part of the TV app: a launcher is running the
 * whole time the TV is on, so it carries none of the player, the extractors or
 * the native code — just Compose, the TV app's type and its focus behaviour.
 *
 * The SF Pro faces are the TV app's own, copied in at build time rather than
 * committed twice; see [CopyFonts].
 */
abstract class CopyFonts : DefaultTask() {
    @get:InputFiles
    abstract val fonts: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("font")
        out.deleteRecursively()
        out.mkdirs()
        fonts.forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
    }
}

val copySfProFonts = tasks.register<CopyFonts>("copySfProFonts") {
    fonts.from(
        listOf("regular", "medium", "semibold", "bold")
            .map { rootProject.file("app/src/main/res/font/sf_pro_display_$it.otf") },
    )
}

android {
    namespace = "com.music.bitchord.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.music.bitchord.launcher"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Installed by hand over adb, so the debug key is enough to sign it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(copySfProFonts, CopyFonts::outputDir)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    // The TV app's pairing; see tv/build.gradle.kts.
    implementation("androidx.compose.foundation:foundation:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    // The focused app's banner tints the canvas, as artwork does in the TV app.
    implementation("androidx.palette:palette-ktx:1.0.0")
    // Plex artwork and now-playing covers; the TV app's versions.
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
}
