plugins {
    id("tuneunseal.android.library")
    alias(libs.plugins.cyclonedx.bom)
}

// Optional local-only injection of real .tupkg packages for the Chicory ART spike.
// The Gradle property points at a directory outside the repository:
//   ./gradlew :core:plugin-host:connectedDebugAndroidTest -PspikeDir=<local plugin dist dir>
// Every *.tupkg file in that directory is copied into build/generated (never
// tracked by git) and embedded into the *androidTest* APK only. Without the
// property the instrumentation test skips itself.
val spikeDir: String? = providers.gradleProperty("spikeDir").orNull

val prepareSpikeAssets by tasks.registering(Sync::class) {
    description = "Stages local-only .tupkg packages into generated androidTest assets."
    from(spikeDir ?: emptyArray<String>()) {
        include("*.tupkg")
    }
    into(layout.buildDirectory.dir("generated/spikeAssets/spike"))
}

android {
    namespace = "com.janeluo.tuneunseal.plugin"

    sourceSets {
        getByName("androidTest") {
            // Synthetic WASM fixtures used by unit tests double as androidTest assets.
            assets.srcDir("src/test/resources")
            assets.srcDir(layout.buildDirectory.dir("generated/spikeAssets"))
        }
    }
}

tasks.matching { it.name == "mergeDebugAndroidTestAssets" }.configureEach {
    dependsOn(prepareSpikeAssets)
}

dependencies {
    implementation(libs.chicory.runtime)
    implementation(libs.chicory.wasi)
    implementation(libs.chicory.log)
    implementation(libs.chicory.wasm)
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":core:model"))
    implementation(project(":core:store"))
    implementation(libs.okhttp)
    implementation(libs.androidx.documentfile)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

tasks.named<org.cyclonedx.gradle.CycloneDxTask>("cyclonedxBom") {
    includeConfigs.set(listOf("releaseRuntimeClasspath"))
    skipConfigs.set(
        listOf(
            "debugRuntimeClasspath",
            "testRuntimeClasspath",
            "androidTestRuntimeClasspath",
            "testReleaseRuntimeClasspath",
        ),
    )
    destination = layout.buildDirectory.dir("reports/cyclonedx").get().asFile
    schemaVersion.set(org.cyclonedx.Version.VERSION_15)
}
