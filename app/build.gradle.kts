plugins {
    id("tuneunseal.android.application")
    alias(libs.plugins.cyclonedx.bom)
}

val measurePluginHost = providers.gradleProperty("measurePluginHost")
    .map(String::toBoolean)
    .getOrElse(false)

// Optional build-time version override, used by the release workflow
// (v* tag pushes and workflow_dispatch re-runs; `-PversionName=0.1.0 -PversionCode=1`)
// and equivalent environment variables.
// Without an override the local/dev defaults below are unchanged.
fun resolvedOverride(propertyName: String, envName: String): String? =
    providers.gradleProperty(propertyName).orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }

val versionNameOverride = resolvedOverride("versionName", "TUNEUNSEAL_VERSION_NAME")
val versionCodeOverride = resolvedOverride("versionCode", "TUNEUNSEAL_VERSION_CODE")?.let { raw ->
    val parsed = raw.toIntOrNull()
    require(parsed != null && parsed > 0) {
        "versionCode override must be a positive integer"
    }
    parsed
}

// Optional release signing. Signing material is never committed: the release
// workflow decodes the keystore from GitHub Secrets into $RUNNER_TEMP and
// injects these environment variables (or matching Gradle properties) for the
// build step only. All four values must be present, otherwise the release build
// stays unsigned (fail-closed on partial configuration). Nothing secret is
// logged or written into the workspace by this script.
val releaseKeystorePath = resolvedOverride("tuneunsealReleaseKeystore", "TUNEUNSEAL_RELEASE_KEYSTORE")
val releaseKeystorePassword =
    resolvedOverride("tuneunsealReleaseKeystorePassword", "TUNEUNSEAL_RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = resolvedOverride("tuneunsealReleaseKeyAlias", "TUNEUNSEAL_RELEASE_KEY_ALIAS")
val releaseKeyPassword =
    resolvedOverride("tuneunsealReleaseKeyPassword", "TUNEUNSEAL_RELEASE_KEY_PASSWORD")

val releaseSigningInputs = listOf(
    releaseKeystorePath,
    releaseKeystorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val releaseSigningConfigured = releaseSigningInputs.all { it != null }
require(releaseSigningInputs.none { it != null } || releaseSigningConfigured) {
    "Incomplete release signing configuration: provide all four of TUNEUNSEAL_RELEASE_KEYSTORE, " +
        "TUNEUNSEAL_RELEASE_KEYSTORE_PASSWORD, TUNEUNSEAL_RELEASE_KEY_ALIAS and " +
        "TUNEUNSEAL_RELEASE_KEY_PASSWORD (or the tuneunsealRelease* Gradle properties)"
}
if (releaseSigningConfigured) {
    require(file(releaseKeystorePath!!).isFile) {
        "Release keystore file does not exist at the configured TUNEUNSEAL_RELEASE_KEYSTORE path"
    }
}

android {
    namespace = "com.janeluo.tuneunseal"

    defaultConfig {
        applicationId = "com.janeluo.tuneunseal"
        versionCode = versionCodeOverride ?: 1
        versionName = versionNameOverride ?: "0.1.0-dev"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
        }
        release {
            // No signing material is committed. When the optional signing inputs
            // are absent the release build intentionally produces an unsigned APK
            // and AUTO_INSTALL_ENABLED stays false.
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (measurePluginHost) {
                // Measurement-only build: keeps the whole plugin-host runtime
                // so the R8-shrunk APK delta can be quantified for the spike.
                proguardFiles("measure-plugin-host.pro")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:store"))
    implementation(project(":core:library"))
    implementation(project(":core:playback"))
    implementation(project(":core:online"))
    implementation(project(":core:update"))
    implementation(project(":core:legal"))
    implementation(project(":core:plugin-host"))

    implementation(project(":feature:home"))
    implementation(project(":feature:library"))
    implementation(project(":feature:playlists"))
    implementation(project(":feature:search"))
    implementation(project(":feature:player"))
    implementation(project(":feature:lyrics"))
    implementation(project(":feature:equalizer"))
    implementation(project(":feature:online"))
    implementation(project(":feature:plugins"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:update"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.documentfile)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

tasks.named<org.cyclonedx.gradle.CycloneDxTask>("cyclonedxBom") {
    includeConfigs.set(listOf("releaseRuntimeClasspath"))
    skipConfigs.set(listOf("debugRuntimeClasspath", "testRuntimeClasspath", "androidTestRuntimeClasspath"))
    destination = layout.buildDirectory.dir("reports/cyclonedx").get().asFile
    schemaVersion.set(org.cyclonedx.Version.VERSION_15)
}
