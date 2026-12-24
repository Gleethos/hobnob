package dev.hobnob.core;

import dev.hobnob.api.LocalDoor;
import dev.hobnob.api.Protocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/// The guest's side: a local server socket, each of whose connections becomes a stream to the host.
/// It never sends anything twice: when a stream breaks, the app's socket ends.
final class Door implements AutoCloseable {

    private static final int SOCKETS = 16;
    private static final Duration TIME_FOR_GREETING = Duration.ofSeconds(5);

    private final Link link;
    private final Protocol protocol;
    private final Background background;
    private final DoorPassword password = DoorPassword.random();
    private final ServerSocket entry;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final Semaphore free = new Semaphore(SOCKETS);

    /// Opens a door to `link`, which belongs to the door from then on.
    Door(Link link, Protocol protocol, Background background) throws IOException {
        this.link = link;
        this.protocol = protocol;
        this.background = background;
        this.entry = new ServerSocket(0, SOCKETS, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        background.start("door", this::acceptSockets);
    }

    LocalDoor address() {
        return switch (protocol.traffic()) {
            case HTTP -> new LocalDoor.Http(URI.create("http://127.0.0.1:" + entry.getLocalPort() + password.pathPrefix()));
            case BYTES -> new LocalDoor.Bytes(new InetSocketAddress(entry.getInetAddress(), entry.getLocalPort()), password.text());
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
            if (free.tryAcquire()) background.start("door-socket", () -> {
                try {
                    lead(socket);
                } finally {
                    free.release();
                }
            });
            else Closing.cutOff(socket, protocol);
        }
    }

    private void lead(Socket socket) {
        open.add(socket);
        try {
            if (entry.isClosed()) throw new IOException("the door is closed");
            // The host hears of a socket only once the password was right.
            String firstLine = FirstLine.read(socket, TIME_FOR_GREETING);
            switch (protocol.traffic()) {
                case HTTP -> {
                    password.requireInRequestLine(firstLine);
                    try (DuplexStream stream = link.open()) {
                        Plumbing.join(socket, stream, (app, host) -> passOnRequests(firstLine, app, host, socket), background);
                    }
                }
                case BYTES -> {
                    password.requireGreeting(firstLine);
                    try (DuplexStream stream = StreamGreeting.send(protocol, link.open())) {
                        Plumbing.join(socket, stream, InputStream::transferTo, background);
                    }
                }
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

    private void passOnRequests(String firstLine, InputStream app, OutputStream host, Socket socket) throws IOException {
        try {
            new HttpRequests(password, app, host).passOn(firstLine);
        } catch (DoorPassword.Missing notForThisDoor) {
            // A later request did not go through the door's address. Nobody would ever answer it.
            Closing.quietly(socket);
            throw notForThisDoor;
        }
    }

    @Override public void close() {
        Closing.quietly(entry);
        open.forEach(socket -> Closing.cutOff(socket, protocol));
        link.close();
    }
}
