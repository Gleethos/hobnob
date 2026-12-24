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
    private static final int STRANGERS = 64;
    private static final Duration TIME_FOR_PASSWORD = Duration.ofSeconds(5);

    private final Link link;
    private final Protocol protocol;
    private final Background background;
    private final DoorPassword password = DoorPassword.random();
    private final ServerSocket entry;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    /// For sockets of which nobody knows yet whether they are the app's, so that others cannot use up its places.
    private final Semaphore freeForStrangers = new Semaphore(STRANGERS);
    private final Semaphore freeForApp = new Semaphore(SOCKETS);

    /// Opens a door to `link`, which belongs to the door from then on.
    Door(Link link, Protocol protocol, Background background) throws IOException {
        this.link = link;
        this.protocol = protocol;
        this.background = background;
        this.entry = new ServerSocket(0, STRANGERS, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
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
            if (freeForStrangers.tryAcquire()) background.start("door-socket", () -> receive(socket));
            else Closing.cutOff(socket, protocol);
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
                freeForStrangers.release();
            }
            if (!freeForApp.tryAcquire()) throw new IOException("the app has too many sockets open");
            try {
                lead(socket, firstLine);
            } finally {
                freeForApp.release();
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
    private void lead(Socket socket, String firstLine) throws IOException, InterruptedException {
        try (DuplexStream stream = link.open()) {
            Plumbing.join(socket, stream, switch (protocol.traffic()) {
                case HTTP -> (app, host) -> passOnRequests(firstLine, app, host, socket);
                case BYTES -> InputStream::transferTo;
            }, background);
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
