package dev.hobnob.api;

/// Something an app [tells][Hobnob#tell] its [Hobnob] to do.
public sealed interface HobnobCommand {

    /// Connect to the peer `host`, which has to be hosting.
    ///
    /// Hobnob tries the [fast way][HobnobWay#FAST] first, for as long as its [HobnobPatience] says, and the
    /// [slow way][HobnobWay#SLOW] only after the fast one failed. How it goes is in
    /// [HobnobState#connectionTo].
    ///
    /// While there is a connection, or one is being made, this does nothing. When the last one is
    /// [HobnobConnection.Unreachable] or [HobnobConnection.Lost], Hobnob tries again. It never does so by itself:
    /// the app knows whether anybody still waits for it.
    ///
    /// The host is not told who asks. On the fast way it sees a made-up peer, always the same one for
    /// this peer and this host, so that two hosts cannot find out that they have the same guest.
    record Connect(HobnobPeerId host) implements HobnobCommand {}

    /// End the connection to the peer `host`, or stop trying to make it. Streams that are still open end.
    record Disconnect(HobnobPeerId host) implements HobnobCommand {}

    /// Let others connect to this peer, and bring them to `listeners`.
    ///
    /// Hobnob goes on with this until it is told otherwise: when a way does not work, for example
    /// because the device is offline, it tries again every few seconds. How it goes is in
    /// [HobnobState#hosting()].
    ///
    /// On the fast way there is room for 16 guests at a time. Further ones come in on the slow way. A guest that uses no
    /// stream may stay, as a person may be about to click on something, but when somebody else needs the place, it is let go: after 30
    /// seconds if the app's listener has never said anything to it, and otherwise after 10 minutes in which nobody said anything. Its connection is then [HobnobConnection.Lost].
    ///
    /// Only one peer at a time can host with the same [HobnobPeerId], on all devices together. With two, a guest gets
    /// to either of them.
    ///
    /// This does nothing when Hobnob already hosts with the same `listeners`. When it hosts with
    /// others, it stops doing that first, and the guests that are connected have to connect again.
    record StartHosting(HobnobListeners listeners) implements HobnobCommand {}

    /// Let nobody connect to this peer any more, and end the streams of the guests that are.
    record StopHosting() implements HobnobCommand {}
}
