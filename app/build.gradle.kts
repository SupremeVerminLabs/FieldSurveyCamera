import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// ---- Versioning -------------------------------------------------------------------------------
// CI builds get an ever-increasing versionCode (needed for in-app updates); local builds stay at 1.
val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
val appVersionName = if (ciRun != null) "0.2.$ciRun" else "0.2.0-local"
val appVersionCode = if (ciRun != null) ciRun + 1 else 1

// ---- Signing: secrets come ONLY from keystore.properties (gitignored) or environment variables ----
// keystore.properties keys: storeFile, storePassword, keyAlias, keyPassword
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(propKey: String, envKey: String): String? =
    (keystoreProps.getProperty(propKey) ?: System.getenv(envKey))?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("storeFile", "FSC_KEYSTORE_FILE")
val haveReleaseKey = releaseStoreFile != null && rootProject.file(releaseStoreFile).exists() &&
    signingValue("storePassword", "FSC_KEYSTORE_PASSWORD") != null &&
    signingValue("keyAlias", "FSC_KEY_ALIAS") != null &&
    signingValue("keyPassword", "FSC_KEY_PASSWORD") != null

android {
    namespace = "com.fieldsurvey.app"
    compileSdk = 36

    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }   // MapLibre native libs: phone + emulator only
        applicationId = "com.fieldsurvey.camera"
        minSdk = 31
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "APP_NAME", "\"Field Survey Camera\"")
        // Where "Check for update" looks (rolling release published by CI; needs a public repository).
        buildConfigField("String", "UPDATE_BASE_URL", "\"https://github.com/SupremeVerminLabs/FieldSurveyCamera/releases/download/latest\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (haveReleaseKey) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = signingValue("storePassword", "FSC_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "FSC_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "FSC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false          // personal sideload build; keeps stack traces readable
            // Without a release key the APK is signed with the machine-local debug key. That installs fine but an update
            // built on another machine will be rejected by Android ("signatures do not match"). See docs/BUILDING.md.
            signingConfig = if (haveReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(libs.maplibre.android)
    implementation(libs.okhttp)
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)   // hosts createComposeRule() in emulator tests; debug builds only
}

// Copies the built APK to dist/ with a versioned name, e.g. FieldSurveyCamera-v0.1.0-1-release.apk
afterEvaluate {
    listOf("Debug", "Release").forEach { variant ->
        val lower = variant.lowercase()
        val copy = tasks.register<Copy>("copyVersioned${variant}Apk") {
            from(layout.buildDirectory.file("outputs/apk/$lower"))
            include("*.apk")
            into(rootProject.layout.projectDirectory.dir("dist"))
            rename { "FieldSurveyCamera-v$appVersionName-$appVersionCode-$lower.apk" }
        }
        tasks.matching { it.name == "assemble$variant" }.configureEach { finalizedBy(copy) }
    }
}
