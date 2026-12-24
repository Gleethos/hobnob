package dev.hobnob.api;

import java.net.InetSocketAddress;

/// Where a host's app waits for its guests: server sockets that it opened on this device.
///
/// Hobnob opens a socket to one of them for each stream of a guest. The two are for telling guests
/// apart, which only the fast way allows:
///
/// - `recognizable`: each guest who comes on the fast way has a local address of its own, such as
///   `127.1.0.7`, as the remote address of all its sockets. The app can hold one back that guesses
///   passwords, without holding back the others.
/// - `anonymous`: guests who come on the slow way all look the same. What one of them does wrong,
///   any of them may have done.
///
/// An app to which this makes no difference uses the same listener for both: [#at].
///
/// @param recognizable where guests of the fast way are brought
/// @param anonymous    where guests of the slow way are brought
/// @throws IllegalArgumentException when one of them is not a loopback address with a port, such as `127.0.0.1:8080`
public record Listeners(InetSocketAddress recognizable, InetSocketAddress anonymous) {

    public Listeners {
        requireLocal(recognizable);
        requireLocal(anonymous);
    }

    /// One listener for all guests.
    public static Listeners at(InetSocketAddress listener) { return new Listeners(listener, listener); }

    private static void requireLocal(InetSocketAddress listener) {
        if (listener.isUnresolved() || !listener.getAddress().isLoopbackAddress() || listener.getPort() == 0)
            throw new IllegalArgumentException("not a loopback address with a port: " + listener);
    }
}
