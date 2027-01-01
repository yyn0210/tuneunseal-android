plugins {
    id("tuneunseal.android.application")
    alias(libs.plugins.cyclonedx.bom)
}

val measurePluginHost = providers.gradleProperty("measurePluginHost")
    .map(String::toBoolean)
    .getOrElse(false)

android {
    namespace = "com.janeluo.tuneunseal"

    defaultConfig {
        applicationId = "com.janeluo.tuneunseal"
        versionCode = 1
        versionName = "0.1.0-dev"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
        }
        release {
            // M0: no release signing material is committed or configured.
            // The release build produces an unsigned APK on purpose and
            // AUTO_INSTALL_ENABLED stays false until D8 (signing) is settled.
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

    if (measurePluginHost) {
        add("implementation", project(":core:plugin-host"))
    }
}

tasks.named<org.cyclonedx.gradle.CycloneDxTask>("cyclonedxBom") {
    includeConfigs.set(listOf("releaseRuntimeClasspath"))
    skipConfigs.set(listOf("debugRuntimeClasspath", "testRuntimeClasspath", "androidTestRuntimeClasspath"))
    destination = layout.buildDirectory.dir("reports/cyclonedx").get().asFile
    schemaVersion.set(org.cyclonedx.Version.VERSION_15)
}
