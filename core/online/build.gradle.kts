plugins {
    id("tuneunseal.android.library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:plugin-host"))
    implementation(project(":core:library"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(project(":core:store"))
}
