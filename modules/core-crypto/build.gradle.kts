// Android library because lazysodium-android and JNA ship as AARs.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.koocheh.crypto"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":modules:core-model"))
    // [UNVERIFIED] Unit tests use a JDK-backed CryptoBackend and never load the native library.
    implementation(libs.lazysodium.android) {
        exclude(group = "net.java.dev.jna", module = "jna")
    }
    implementation("${libs.jna.get().module}:${libs.jna.get().versionConstraint.requiredVersion}@aar")

    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}
