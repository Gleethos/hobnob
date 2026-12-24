package dev.hobnob.api;

/// How it goes with the connection to a host.
public sealed interface HobnobConnection {

    /// Hobnob is trying.
    ///
    /// @param trying the way it is trying now. [HobnobWay#SLOW] means that the fast one has failed already
    record Connecting(HobnobWay trying) implements HobnobConnection {}

    /// The host was reached, and `door` leads to it.
    ///
    /// The app opens as many sockets to the door as it needs, up to 16 at a time; one more is closed at
    /// once. It may take its time, and open the first one much later.
    ///
    /// When a device is offline for some seconds, what was sent meanwhile arrives later, and nothing else happens. A longer
    /// outage ends all sockets. On the fast way, Hobnob notices that after about half a minute, and this becomes [Lost]. On the slow way it does not: an app whose sockets keep
    /// ending tells Hobnob to [disconnect][HobnobCommand.Disconnect] and to [connect][HobnobCommand.Connect] again.
    ///
    /// @param door the local address to open sockets to
    /// @param way  how the bytes get to the host, which tells what to expect of them
    record Connected(HobnobDoor door, HobnobWay way) implements HobnobConnection {}

    /// Neither way led to the host. It may be switched off, or one of the devices may be offline.
    ///
    /// @param fastWay why the fast way did not work
    /// @param slowWay why the slow way did not work
    record Unreachable(HobnobTrouble fastWay, HobnobTrouble slowWay) implements HobnobConnection {}

    /// There was a connection, and it broke off. Its door leads nowhere any more.
    record Lost() implements HobnobConnection {}
}
