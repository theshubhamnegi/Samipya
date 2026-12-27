pluginManagement {
    repositories {
        google()
        if (providers.environmentVariable("SAMIPYA_MAVEN_CENTRAL_MIRROR").orNull == "google") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        } else {
            mavenCentral()
        }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.environmentVariable("SAMIPYA_MAVEN_CENTRAL_MIRROR").orNull == "google") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        } else {
            mavenCentral()
        }
    }
}

rootProject.name = "Samipya"
include(":app")
