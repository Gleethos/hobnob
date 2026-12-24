package dev.hobnob.api;

/// How a way into a host is.
public sealed interface Readiness {

    /// It is being set up.
    record Preparing() implements Readiness {}

    /// It is set up. Whether others get through to it shows only when one does: the networks in between may
    /// block it, and right after setting up the slow way, others may need up to a minute to find it.
    record Ready() implements Readiness {}

    /// It could not be set up, for example because the device is offline, or it broke down. Hobnob goes on trying.
    record TryingAgain(Trouble why) implements Readiness {}

    /// It cannot be used on this device, and Hobnob does not try again.
    record Unavailable(Trouble why) implements Readiness {}
}
