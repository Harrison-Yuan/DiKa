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
        // Vendored third-party AARs (sherpa-onnx) laid out as a Maven repo: library modules
        // cannot depend on a direct local .aar file (AGP refuses it while building an AAR).
        maven { url = uri(file("libs/m2")) }
    }
}

rootProject.name = "DiKa"
include(":app")
include(":bydauto-stubs")
include(":voice-core")
include(":voice-models")
include(":voice-input")
include(":voice-asr")
include(":voice-nlu")
include(":voice-tts")
include(":agent")
include(":voice-session")
include(":car-core")
include(":baselineprofile")
