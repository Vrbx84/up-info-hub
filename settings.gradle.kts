pluginManagement {
    repositories {
        google()
        maven("https://cache-redirector.jetbrains.com/maven-central")
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.google.com")
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://cache-redirector.jetbrains.com/maven-central")
        mavenCentral()
        maven("https://jitpack.io")
        maven("https://maven.google.com")
    }
}
rootProject.name = "UP Bhulekh App"
include(":app")