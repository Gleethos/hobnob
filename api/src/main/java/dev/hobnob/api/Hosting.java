package dev.hobnob.api;

/// Whether others can connect to this peer.
public sealed interface Hosting {

    /// They cannot: this peer was not told to host.
    record Off() implements Hosting {}

    /// They can, on each way that is [ready][Readiness.Ready].
    ///
    /// @param listeners where the guests are brought to
    /// @param fastWay   how the fast way in is
    /// @param slowWay   how the slow way in is
    record On(Listeners listeners, Readiness fastWay, Readiness slowWay) implements Hosting {}
}
