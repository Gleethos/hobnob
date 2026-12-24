package dev.hobnob.api;

/// How it goes with the connection to a host.
public sealed interface Connection {

    /// Hobnob is trying.
    ///
    /// @param trying the way it is trying now. [Speed#SLOW] means that the fast one has failed already
    record Connecting(Speed trying) implements Connection {}

    /// The host was reached, and `door` leads to it.
    ///
    /// The app opens as many sockets to the door as it needs, up to 16 at a time; one more is closed at
    /// once. A socket may still end early, when the devices lose each other. Hobnob often notices that
    /// too, and then this becomes [Lost], but on the slow way it may not: an app whose sockets keep
    /// ending tells Hobnob to [disconnect][Command.Disconnect] and to [connect][Command.Connect] again.
    ///
    /// @param door  the local address to open sockets to
    /// @param speed what the app can expect of them
    record Connected(LocalDoor door, Speed speed) implements Connection {}

    /// Neither way led to the host. It may be switched off, or one of the devices may be offline.
    ///
    /// @param fastWay why the fast way did not work
    /// @param slowWay why the slow way did not work
    record Unreachable(Trouble fastWay, Trouble slowWay) implements Connection {}

    /// There was a connection, and it broke off. Its door leads nowhere any more.
    record Lost() implements Connection {}
}
