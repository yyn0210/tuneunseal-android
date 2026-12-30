plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.cyclonedx.bom) apply false
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}

// Aggregate the CycloneDX SBOMs of the shipped application and the plugin host.
// The plugin host is kept out of the default app dependency graph during M0
// (see docs/adr/0001-tech-stack-and-plugin-runtime.md), so its runtime
// dependencies get their own SBOM and are merged by tools/generate_third_party_notices.py.
tasks.register("sbom") {
    group = "compliance"
    description = "Generates CycloneDX SBOMs for :app and :core:plugin-host."
    dependsOn(":app:cyclonedxBom", ":core:plugin-host:cyclonedxBom")
}
