package dev.hobnob.api;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/// A local address that leads to a host. The app opens ordinary sockets to it, and each one arrives
/// at the host's [listener][HobnobListeners] as a socket of its own. With [HTTP][Http], the requests on one socket may arrive on several.
///
/// Every program on the device could open a socket to a local address, also one of another person who
/// uses the device. So a door has a secret in it, and closes every socket that does not begin with
/// the secret within 5 seconds. An app keeps the secret to itself, and out of its logs.
///
/// Which kind of door it is depends on the [HobnobProtocol].
public sealed interface HobnobDoor {

    /// The door for a protocol that is [HTTP][HobnobProtocol.Traffic#HTTP].
    ///
    /// Any client for HTTP/1.1 and for WebSocket can use it, also one that sends several requests on one
    /// socket. Hobnob takes the secret out of the path and the headers of each request, and leaves out an offer to go on
    /// with HTTP/2, and changes nothing else. A request whose headers contradict each other about its length ends the socket.
    ///
    /// The client can keep as many sockets open as it likes. Up to 16 requests are under way at a time, and further ones wait for their turn. A stream of events and a WebSocket are
    /// under way for as long as they last. A request that has waited for 30 seconds gets an answer with the status 503, and the host has not heard of it.
    ///
    /// The host sees the port of the door in the header `Host`. A link in a page, or a redirect, that begins with `/`
    /// does not lead through the door, but to an answer with the status 403. So the host uses relative ones, such as `soup` instead of `/soup`.
    ///
    /// An app that opens this address in a browser should know that browsers keep addresses, and with them the secret, in their history,
    /// and that a page of the host can read its own address. The secret is of no use once the connection has ended.
    ///
    /// The client keeps its side of the socket open until it has the answer, as all common clients do. On the slow way,
    /// a host cannot answer any more after `shutdownOutput()`.
    ///
    /// @param base what every address of the host begins with, such as
    ///             `http://127.0.0.1:40123/kX0…Zw/`. The host's `/soup` is `base.resolve("soup")`
    record Http(URI base) implements HobnobDoor {
        /// Leaves out the secret, which would otherwise end up in a log.
        @Override public String toString() { return "Http[" + base.resolve("/") + "...]"; }
    }

    /// The door for a protocol that is [any bytes][HobnobProtocol.Traffic#BYTES].
    ///
    /// The app may finish sending on a socket, with `shutdownOutput()`, and still read what the host has to say, and the
    /// other way round. A socket that ends normally has brought everything that the other side sent. When it was cut
    /// off before that, because the connection broke or the program at the other end broke it off, it ends with an error.
    ///
    /// @param address  where to open a socket to
    /// @param password what the app sends first on each socket, as [#greeting()] has it
    record Bytes(InetSocketAddress address, String password) implements HobnobDoor {

        /// The first bytes to send on each socket. They do not reach the host: everything after them does.
        public byte[] greeting() { return (password + "\n").getBytes(StandardCharsets.US_ASCII); }

        /// Leaves out the password, which would otherwise end up in a log.
        @Override public String toString() { return "Bytes[" + address + "]"; }
    }
}
