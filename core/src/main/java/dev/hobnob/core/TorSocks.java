package dev.hobnob.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/// Asks a running Tor program for a connection to another peer, in the language SOCKS 5 (RFC 1928).
final class TorSocks {

    /// The port at which a host's onion service listens. It is a part of the agreement between peers.
    static final int PORT = 80;

    /// The route for which no login is needed.
    static final int USUAL_ROUTE = 0;

    private static final int VERSION = 5;
    private static final int WITHOUT_LOGIN = 0;
    private static final int WITH_LOGIN = 2;
    private static final int VERSION_OF_LOGIN = 1;
    private static final int CONNECT = 1;
    private static final int RESERVED = 0;
    private static final int NAME = 3;
    private static final int MILLIS_BETWEEN_CHECKS = 100;

    private final Socket socket;
    private final TorDeadline deadline;

    private TorSocks(Socket socket, TorDeadline deadline) {
        this.socket = socket;
        this.deadline = deadline;
    }

    /// A socket that leads to `host`, or the reason why there is none.
    ///
    /// @param route any number. Two numbers do not share a route to the same host
    static Socket connect(int socksPort, OnionAddress host, int route, TorDeadline deadline) throws IOException, InterruptedException {
        var socket = new Socket(Proxy.NO_PROXY);
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), socksPort), deadline.millisLeft());
            var socks = new TorSocks(socket, deadline);
            socks.logIn(route);
            socks.askFor(host);
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException | InterruptedException | RuntimeException failed) {
            socket.close();
            throw failed;
        }
    }

    /// Tor accepts any name and password (RFC 1929), and keeps those apart that differ.
    private void logIn(int route) throws IOException, InterruptedException {
        int method = route == USUAL_ROUTE ? WITHOUT_LOGIN : WITH_LOGIN;
        send(VERSION, 1, method);
        if (read() != VERSION || read() != method) throw TorProblem.failed("Tor SOCKS refused the authentication method");
        if (method == WITHOUT_LOGIN) return;
        byte[] name = ("route-" + route).getBytes(StandardCharsets.US_ASCII);
        send(VERSION_OF_LOGIN, name.length);
        socket.getOutputStream().write(name);
        send(1, '-');
        if (read() != VERSION_OF_LOGIN || read() != 0) throw TorProblem.failed("Tor SOCKS refused the login");
    }

    private void askFor(OnionAddress host) throws IOException, InterruptedException {
        byte[] name = host.host().getBytes(StandardCharsets.US_ASCII);
        send(VERSION, CONNECT, RESERVED, NAME, name.length);
        socket.getOutputStream().write(name);
        send(PORT >>> 8, PORT & 0xff);
        if (read() != VERSION) throw TorProblem.failed("Invalid Tor SOCKS response");
        int status = read();
        if (status != 0) throw TorProblem.failed("Tor could not connect to the onion service (SOCKS status " + status + ")");
        if (read() != RESERVED) throw TorProblem.failed("Invalid Tor SOCKS response");
        skip(lengthOfAddress(read()) + 2);
    }

    /// The answer ends with an address and a port, which mean nothing here.
    private int lengthOfAddress(int type) throws IOException, InterruptedException {
        return switch (type) {
            case 1 -> 4;
            case NAME -> read();
            case 4 -> 16;
            default -> throw TorProblem.failed("Invalid Tor SOCKS address type");
        };
    }

    private void send(int... bytes) throws IOException {
        byte[] message = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) message[i] = (byte) bytes[i];
        socket.getOutputStream().write(message);
    }

    private void skip(int bytes) throws IOException, InterruptedException {
        for (int i = 0; i < bytes; i++) read();
    }

    private int read() throws IOException, InterruptedException {
        while (true) {
            // A read does not notice an interruption, so it never lasts long.
            if (Thread.interrupted()) throw new InterruptedException();
            socket.setSoTimeout(Math.min(MILLIS_BETWEEN_CHECKS, deadline.millisLeft()));
            try {
                int next = socket.getInputStream().read();
                if (next < 0) throw TorProblem.failed("Tor closed the connection before it was made");
                return next;
            } catch (SocketTimeoutException nothingYet) {
                // On to the next check.
            }
        }
    }
}
