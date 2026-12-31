plugins {
    id("tuneunseal.android.library.compose")
}

dependencies {
    api(project(":core:model"))
    api(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
}
