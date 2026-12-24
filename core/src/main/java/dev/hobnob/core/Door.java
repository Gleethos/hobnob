package dev.hobnob.core;

import dev.hobnob.api.HobnobDoor;
import dev.hobnob.api.HobnobProtocol;

import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The guest's side: a local server socket, each of whose connections becomes a stream to the host.
/// It never sends anything twice: when a stream breaks, the app's socket ends.
final class Door implements AutoCloseable {

    private static final int STRANGERS = 1024;
    private static final Duration TIME_FOR_PASSWORD = Duration.ofSeconds(5);
    private static final Duration TIME_FOR_REST = Duration.ofSeconds(1);

    private final Link link;
    private final HobnobProtocol protocol;
    private final Background background;
    private final DoorPassword password = DoorPassword.random();
    private final ServerSocket entry;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    /// The sockets that have not said the password yet, the oldest one first. Nobody knows whether they are the app's.
    private final Set<Socket> strangers = new LinkedHashSet<>();
    private final DoorPlaces places = new DoorPlaces();

    /// Opens a door to `link`, which belongs to the door from then on.
    Door(Link link, HobnobProtocol protocol, Background background) throws IOException {
        this.link = link;
        this.protocol = protocol;
        this.background = background;
        this.entry = new ServerSocket(0, STRANGERS, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        background.start("door", this::acceptSockets);
    }

    HobnobDoor address() {
        return switch (protocol.traffic()) {
            case HTTP -> new HobnobDoor.Http(URI.create("http://127.0.0.1:" + entry.getLocalPort() + password.pathPrefix()));
            case BYTES -> new HobnobDoor.Bytes(new InetSocketAddress(entry.getInetAddress(), entry.getLocalPort()), password.text());
        };
    }

    void awaitEndOfLink() throws InterruptedException { link.awaitEnd(); }

    private void acceptSockets() {
        while (!entry.isClosed()) {
            Socket socket;
            try {
                socket = entry.accept();
            } catch (IOException closed) {
                return;
            }
            welcome(socket);
            background.start("door-socket", () -> receive(socket));
        }
    }

    /// When there are too many strangers, the one that has been silent for the longest time has to go. If the newest one had to, a program that
    /// opens sockets and says nothing would keep the app out.
    private void welcome(Socket socket) {
        synchronized (strangers) {
            strangers.add(socket);
            if (strangers.size() <= STRANGERS) return;
            Socket oldest = strangers.iterator().next();
            strangers.remove(oldest);
            Closing.cutOff(oldest, protocol);
        }
    }

    private void isNoStranger(Socket socket) {
        synchronized (strangers) {
            strangers.remove(socket);
        }
    }

    private void receive(Socket socket) {
        open.add(socket);
        try {
            if (entry.isClosed()) throw new IOException("the door is closed");
            String firstLine;
            try {
                firstLine = FirstLine.read(socket, TIME_FOR_PASSWORD);
                requirePassword(firstLine);
            } catch (WrongPassword wrong) {
                explain(socket, "403 Forbidden", """
                        This address leads to another device, but only together with the first part of its path, which is missing here.
                        If a page of that device brought you here: its links have to be relative ones, such as "soup" instead of "/soup".
                        """);
                throw wrong;
            } finally {
                isNoStranger(socket);
            }
            switch (protocol.traffic()) {
                case HTTP -> leadRequests(socket, firstLine);
                case BYTES -> lead(socket);
            }
        } catch (IOException broken) {
            Closing.cutOff(socket, protocol);
        } catch (InterruptedException closing) {
            Closing.cutOff(socket, protocol);
            Thread.currentThread().interrupt();
        } finally {
            open.remove(socket);
            Closing.quietly(socket);
        }
    }

    private void requirePassword(String firstLine) throws IOException {
        switch (protocol.traffic()) {
            case HTTP -> password.requireInRequestLine(firstLine);
            case BYTES -> password.requireGreeting(firstLine);
        }
    }

    /// Answers a web request that the host does not hear of, so that a person can find out why.
    private void explain(Socket socket, String status, String text) throws IOException {
        if (protocol.traffic() != HobnobProtocol.Traffic.HTTP) return;
        byte[] why = text.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + why.length + "\r\nConnection: close\r\n\r\n";
        var output = socket.getOutputStream();
        output.write(head.getBytes(StandardCharsets.US_ASCII));
        output.write(why);
        socket.shutdownOutput();
        // Without reading the rest of the request, closing the socket could destroy the answer.
        long deadline = System.nanoTime() + TIME_FOR_REST.toNanos();
        var input = socket.getInputStream();
        byte[] rest = new byte[8192];
        for (long left; (left = Duration.ofNanos(deadline - System.nanoTime()).toMillis()) > 0; ) {
            socket.setSoTimeout((int) left);
            if (input.read(rest) < 0) return;
        }
    }

    /// The host hears of a socket only now that the password was right.
    private void lead(Socket socket) throws IOException, InterruptedException {
        try (var place = places.take(); DuplexStream stream = link.open()) {
            Plumbing.join(socket, new Noticed(stream, place::isHeardOf), (app, host) -> {
                app.transferTo(host);
                place.onlyWaits(() -> {
                    Closing.cutOff(socket, protocol);
                    Closing.quietly(stream);
                });
            }, background);
        }
    }

    private void leadRequests(Socket socket, String firstLine) throws IOException, InterruptedException {
        try (var stream = new HttpStream(link, places)) {
            Plumbing.join(socket, stream, (app, host) -> {
                try {
                    new HttpRequests(password, app, host, stream).passOn(firstLine);
                    stream.onlyWaits();
                } catch (NoPlace late) {
                    explain(socket, "503 Service Unavailable", """
                            The app has too many requests under way at the same time. The host has not heard of this one.
                            """);
                    throw late;
                }
            }, background);
        }
    }

    /// A stream that tells each time that the host said something.
    private record Noticed(DuplexStream stream, Runnable whenHeardOf) implements DuplexStream {

        @Override public InputStream input() throws IOException {
            return new FilterInputStream(stream.input()) {
                @Override public int read(byte[] into, int offset, int length) throws IOException {
                    int read = super.read(into, offset, length);
                    whenHeardOf.run();
                    return read;
                }
            };
        }

        @Override public OutputStream output() throws IOException { return stream.output(); }
        @Override public void finishOutput() throws IOException { stream.finishOutput(); }
        @Override public void close() { stream.close(); }
    }
    @Override public void close() {
        Closing.quietly(entry);
        places.close();
        open.forEach(socket -> Closing.cutOff(socket, protocol));
        link.close();
    }
}
