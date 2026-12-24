package dev.hobnob.api;

/// How it goes with the connection to a host.
public sealed interface HobnobConnection {

    /// Hobnob is trying.
    ///
    /// @param trying the way it is trying now. [HobnobWay#SLOW] means that the fast one has failed already
    record Connecting(HobnobWay trying) implements HobnobConnection {}

    /// The host was reached, and `door` leads to it.
    ///
    /// The app may have 16 sockets to the door open at a time, or, with [HTTP][HobnobDoor.Http], 16 requests under way. One more waits until another one has ended, and is given up when that
    /// takes longer than 30 seconds. The app may take its time, and open the first one much later.
    ///
    /// When a device is offline for some seconds, what was sent meanwhile arrives later, and nothing else happens. A longer
    /// outage, or a host that has left, ends all sockets, and this becomes [Lost]:
    ///
    /// - On the **fast way**, Hobnob notices by itself: at once when the host was closed, and otherwise after about half a minute.
    /// - On the **slow way**, nobody tells Hobnob. It looks for the host when a socket was cut off, or when a new one does not get there, and that may take as
    ///   long as the [patience][HobnobPatience] for this way. While the app does nothing, this stays as it is.
    ///
    /// A socket may end a little earlier than the state says `Lost`. When the host's app runs, but does not take a socket, only that socket ends.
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
