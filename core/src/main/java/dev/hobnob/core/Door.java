package dev.hobnob.core;

import dev.hobnob.api.HobnobDoor;
import dev.hobnob.api.HobnobProtocol;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The guest's side: a local server socket, each of whose connections becomes a stream to the host.
/// It never sends anything twice: when a stream breaks, the app's socket ends.
final class Door implements AutoCloseable {

    private static final int STRANGERS = 64;
    private static final Duration TIME_FOR_PASSWORD = Duration.ofSeconds(5);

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
            } finally {
                isNoStranger(socket);
            }
            try (var place = places.take()) {
                lead(socket, firstLine, place);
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

    /// The host hears of a socket only now that the password was right.
    private void lead(Socket socket, String firstLine, DoorPlaces.Place place) throws IOException, InterruptedException {
        try (DuplexStream stream = link.open()) {
            Plumbing.join(socket, new Noticed(stream, place::isHeardOf), (app, host) -> {
                switch (protocol.traffic()) {
                    case HTTP -> new HttpRequests(password, app, host).passOn(firstLine);
                    case BYTES -> app.transferTo(host);
                }
                place.onlyWaits(() -> {
                    Closing.cutOff(socket, protocol);
                    Closing.quietly(stream);
                });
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
        open.forEach(socket -> Closing.cutOff(socket, protocol));
        link.close();
    }
}
