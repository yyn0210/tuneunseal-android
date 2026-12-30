import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val compileSdkVersion = catalog.findVersion("compileSdk").get().requiredVersion.toInt()
val minSdkVersion = catalog.findVersion("minSdk").get().requiredVersion.toInt()

extensions.configure<LibraryExtension> {
    namespace = "com.janeluo.tuneunseal." +
        project.path.trimStart(':').replace(':', '.').replace('-', '_')
    compileSdk = compileSdkVersion

    defaultConfig {
        minSdk = minSdkVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "META-INF/*.kotlin_module",
        )
    }
}

extensions.configure<KotlinAndroidProjectExtension> {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    add("coreLibraryDesugaring", catalog.findLibrary("desugar-jdk-libs").get())
    val composeBom = catalog.findLibrary("androidx-compose-bom").get()
    add("implementation", platform(composeBom))
    add("implementation", catalog.findLibrary("androidx-compose-ui").get())
    add("implementation", catalog.findLibrary("androidx-compose-ui-graphics").get())
    add("implementation", catalog.findLibrary("androidx-compose-ui-tooling-preview").get())
    add("implementation", catalog.findLibrary("androidx-compose-material3").get())
    add("debugImplementation", catalog.findLibrary("androidx-compose-ui-tooling").get())
    add("testImplementation", catalog.findLibrary("junit").get())
}
