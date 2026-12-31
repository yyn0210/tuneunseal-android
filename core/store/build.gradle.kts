plugins {
    id("tuneunseal.android.library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.kotlinx.serialization.json)
}
