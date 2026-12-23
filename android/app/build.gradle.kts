plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.audiofonyx.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "org.audiofonyx.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 44
        versionName = "0.1.0-dev.44"
        manifestPlaceholders["appLabel"] = "@string/app_name"

        ndk {
            // Ship only the ABIs built by scripts/build-android-native.sh.
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
        }
    }

    // -PphoneTest builds a separate app that can live next to a normal install
    // on a personal phone without touching its data.
    if (providers.gradleProperty("phoneTest").isPresent) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".dev"
            manifestPlaceholders["appLabel"] = "AudioFonyx Dev"
        }
    }

    buildFeatures {
        compose = true
    }

    sourceSets.getByName("main").kotlin.directories.add("src/main/generated/uniffi")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Release builds pass -PreleaseVersion=X.Y.Z or X.Y.Z-beta.N, which replaces the
// development version above. The code grows with every beta and stable:
// X * 10000000 + Y * 100000 + Z * 1000 + N, where a stable counts as N = 999.
providers.gradleProperty("releaseVersion").orNull?.let { release ->
    val match = requireNotNull(
        Regex("""(0|[1-9]\d{0,2})\.(0|[1-9]\d?)\.(0|[1-9]\d?)(?:-beta\.([1-9]\d{0,2}))?""")
            .matchEntire(release),
    ) { "releaseVersion must be X.Y.Z or X.Y.Z-beta.N: $release" }
    val (major, minor, patch, beta) = match.destructured
    val number = if (beta.isEmpty()) 999 else beta.toInt()
    require(major.toInt() <= 209 && (beta.isEmpty() || number < 999)) { "releaseVersion out of range: $release" }
    val code = major.toInt() * 10_000_000 + minor.toInt() * 100_000 + patch.toInt() * 1000 + number
    require(code > 44) { "releaseVersion must be newer than the development builds: $release" }
    android.defaultConfig {
        versionCode = code
        versionName = release
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.11.0")

    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    debugImplementation("androidx.compose.ui:ui-tooling")
}

val buildRustAndroid = tasks.register<Exec>("buildRustAndroid") {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("bash", "scripts/build-android-native.sh")
    inputs.files(fileTree(rootProject.projectDir.parentFile) {
        include(
            "Cargo.toml", "Cargo.lock", "crates/**/Cargo.toml", "crates/**/*.rs",
            "crates/**/uniffi.toml", "crates/**/migrations/*.sql",
            "scripts/build-android-native.sh",
        )
    })
    outputs.dir(layout.projectDirectory.dir("src/main/jniLibs"))
    outputs.dir(layout.projectDirectory.dir("src/main/generated/uniffi"))
}

tasks.named("preBuild").configure {
    dependsOn(buildRustAndroid)
}
