pluginManagement {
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
        // LiveKit's audio router (com.github.davidliu:audioswitch) is published on JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "VoiceRoom"
include(":app")
