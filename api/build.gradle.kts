plugins {
    id("hobnob.java-library")
}

description = "What an app sees of Hobnob: immutable values, and the one interface Hobnob."

dependencies {
    // Persistent collections: the only collection types in Hobnob's values.
    api("io.github.globaltcad:sprouts:2.8.1")
}
