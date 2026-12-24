package dev.hobnob.api;

/// How a way into a host is.
public sealed interface HobnobReadiness {

    /// It is being set up.
    record Preparing() implements HobnobReadiness {}

    /// It is set up, and connected to the servers that help others to find it. Whether somebody gets through shows only
    /// when somebody does: the networks in between may still block it. On the slow way, others may need
    /// up to a minute to find a host that has just become ready.
    ///
    /// When the device goes offline, the fast way becomes [TryingAgain] after about 15 seconds. The slow way notices
    /// that late, or not at all.
    record Ready() implements HobnobReadiness {}

    /// It does not work now, for example because the device is offline. Hobnob goes on trying, and the app has nothing to do.
    record TryingAgain(HobnobTrouble why) implements HobnobReadiness {}

    /// It cannot be used on this device, and Hobnob does not try again.
    record Unavailable(HobnobTrouble why) implements HobnobReadiness {}
}
