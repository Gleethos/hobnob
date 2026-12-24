plugins {
    id("hobnob.java-library")
}

description = "What is behind the interface Hobnob: the ways to reach a peer, and what is decided about them."

dependencies {
    api(project(":api"))

    // The fast way. The slow way is a program, which the app brings along: see docs/HOW-IT-WORKS.md.
    implementation("computer.iroh:iroh:1.2.0")
}
