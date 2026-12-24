package dev.hobnob.api;

import java.net.Inet4Address;
import java.net.InetSocketAddress;

/// Where a host's app waits for its guests: server sockets that it opened on this device.
///
/// Hobnob opens a socket to one of them for each stream of a guest. There can be one for each [HobnobWay], because only
/// on the fast way can the app tell its guests apart:
///
/// - On the **fast way**, guests are recognizable: each one has a local address of its own, such as `127.1.0.7`, as the
///   remote address of all its sockets, and gets the same one when it comes again, until the host's Hobnob is closed. The app can hold one back that guesses
///   passwords, without holding back the others.
/// - On the **slow way**, guests are anonymous: all of them come from `127.0.0.1`. What one of them does
///   wrong, any of them may have done.
///
/// Two things to keep in mind. A guest that makes itself a new [HobnobPeerSecret] gets a new address, so this slows down somebody who
/// guesses, but only a password that is too long to guess keeps them out. And programs on this device come from `127.0.0.1`
/// too, so that address is no reason to trust anybody.
///
/// They are IPv4 addresses because IPv6 has only one address for a device itself, which could not tell guests apart. This says
/// nothing about the way between the devices, which uses both IPv4 and IPv6.
///
/// An app to which this makes no difference uses the same listener for both: [#at].
///
/// @param fastWay where guests of the fast way are brought
/// @param slowWay where guests of the slow way are brought
/// @throws IllegalArgumentException when one of them is not an IPv4 loopback address with a port, such as `127.0.0.1:8080`
public record HobnobListeners(InetSocketAddress fastWay, InetSocketAddress slowWay) {

    public HobnobListeners {
        requireLocal(fastWay);
        requireLocal(slowWay);
    }

    /// One listener for all guests.
    public static HobnobListeners at(InetSocketAddress listener) { return new HobnobListeners(listener, listener); }

    private static void requireLocal(InetSocketAddress listener) {
        boolean isLocal = listener.getAddress() instanceof Inet4Address address && address.isLoopbackAddress();
        if (!isLocal || listener.getPort() == 0)
            throw new IllegalArgumentException("not an IPv4 loopback address with a port, such as 127.0.0.1:8080: " + listener);
    }
}
