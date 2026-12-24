package dev.hobnob.api;

/// Whether others can connect to this peer.
public sealed interface HobnobHosting {

    /// They cannot: this peer was not told to host.
    record Off() implements HobnobHosting {}

    /// They can, on each way that is [ready][HobnobReadiness.Ready].
    ///
    /// @param listeners where the guests are brought to
    /// @param fastWay   how the fast way in is
    /// @param slowWay   how the slow way in is
    record On(HobnobListeners listeners, HobnobReadiness fastWay, HobnobReadiness slowWay) implements HobnobHosting {}
}
