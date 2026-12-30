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
        // sherpa-onnx publishes its AAR on GitHub only. gradle/verification-metadata.xml pins it.
        exclusiveContent {
            forRepository {
                ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
                    patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeGroup("com.k2fsa.sherpa.onnx") }
        }
    }
}

rootProject.name = "IntentAndroid"
include(":app", ":core:protocol", ":tailcat", ":tailcat:native")

include(":terminal-emulator")
