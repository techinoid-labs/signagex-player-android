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
        // SGX-018: Removed deprecated jcenter() — sunset May 2021, replaced by Maven Central
        maven("https://jitpack.io")
    }
}
rootProject.name = "signagex.ai"
include(":app")
include (":mqtt")


 