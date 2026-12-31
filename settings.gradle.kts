pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "tuneunseal-android"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")

include(":core:model")
include(":core:designsystem")
include(":core:store")
include(":core:library")
include(":core:playback")
include(":core:plugin-host")
include(":core:online")
include(":core:update")
include(":core:legal")

include(":feature:home")
include(":feature:library")
include(":feature:playlists")
include(":feature:search")
include(":feature:player")
include(":feature:lyrics")
include(":feature:equalizer")
include(":feature:online")
include(":feature:plugins")
include(":feature:settings")
include(":feature:update")
