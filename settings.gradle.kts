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
        // NewPipe Extractor (the YouTube engine) is published on JitPack only.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "GrabPro"
include(":app")
