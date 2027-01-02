plugins {
    id("tuneunseal.android.library.compose")
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:online"))
    implementation(libs.androidx.activity.compose)
}
