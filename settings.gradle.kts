pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "hobnob"

include("api", "core", "platforms", "specs")
