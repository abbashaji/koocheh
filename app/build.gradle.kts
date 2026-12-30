plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun prop(name: String): String = providers.gradleProperty(name).get()

// The root of the invite chain, 64 hex digits. Empty means no invite is trusted.
val founderKey = providers.gradleProperty("koocheh.founderKey").getOrElse("")
require(founderKey.matches(Regex("([0-9a-fA-F]{64})?"))) { "koocheh.founderKey must be 64 hex digits" }
val founderBuild = providers.gradleProperty("koocheh.founder").getOrElse("false").toBoolean()

android {
    namespace = "org.koocheh"
    compileSdk = 34

    defaultConfig {
        applicationId = prop("koocheh.applicationId")
        minSdk = prop("koocheh.minSdk").toInt()
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
        resValue("string", "app_label", prop("koocheh.appLabel"))
        buildConfigField("String", "FOUNDER_KEY", "\"$founderKey\"")
        buildConfigField("boolean", "FOUNDER", founderBuild.toString())
    }

    // [UNVERIFIED] Reproducible builds: no Play-signed dependency block in the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        // [UNVERIFIED] Reproducible builds: no git information in the output.
        configureEach {
            vcsInfo.include = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            ndk { debugSymbolLevel = "NONE" }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // Real modules wired in ServiceLocator.kt: modules/core-model, modules/core-crypto, modules/core-psi,
    // modules/storage, modules/transport-ble, modules/disclosure, modules/familiar, modules/security,
    // modules/invites, modules/chat, modules/pilot.
    implementation(project(":modules:core-model"))
    implementation(project(":modules:core-crypto"))
    implementation(project(":modules:core-psi"))
    implementation(project(":modules:storage"))
    implementation(project(":modules:transport-ble"))
    implementation(project(":modules:disclosure"))
    implementation(project(":modules:familiar"))
    implementation(project(":modules:security"))
    implementation(project(":modules:invites"))
    implementation(project(":modules:chat"))
    implementation(project(":modules:pilot"))

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // FakePsiEngine is insecure: debug builds only. Release has no PSI engine until a library is chosen.
    debugImplementation(testFixtures(project(":modules:core-psi")))
    testImplementation(testFixtures(project(":modules:core-psi")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

apply(from = "../gradle/reproducible.gradle.kts")
