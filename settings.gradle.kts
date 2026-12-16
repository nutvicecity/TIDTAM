pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipe Extractor
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "YT-MP3"
include(":app")
include(":finder")
include(":fbdl")
include(":gps")
