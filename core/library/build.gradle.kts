plugins {
    id("tuneunseal.android.library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:store"))

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
