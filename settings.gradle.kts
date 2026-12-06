pluginManagement {
    repositories {
        google()
        // Google's Maven Central mirror; settings vals are not visible in this block.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

// Google's Maven Central mirror avoids Maven Central rate limits (HTTP 429) on shared CI runners.
val mavenCentralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(mavenCentralMirror)
        mavenCentral()
    }
}

rootProject.name = "IntentAndroid"
include(":app", ":core:protocol", ":tailcat", ":tailcat:native")

include(":terminal-emulator")
