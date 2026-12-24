package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/// The host's side: brings each stream of a guest to the app's listener, as a socket of its own.
final class ListenerBridge implements AutoCloseable {

    private static final int STREAMS = 512;
    private static final Duration TIME_FOR_GREETING = Duration.ofSeconds(15);
    private static final int MILLIS_TO_CONNECT = 3_000;

    private final InetSocketAddress listener;
    private final HobnobProtocol protocol;
    private final Background background;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final Semaphore free = new Semaphore(STREAMS);
    private volatile boolean closed;

    ListenerBridge(InetSocketAddress listener, HobnobProtocol protocol, Background background) {
        this.listener = listener;
        this.protocol = protocol;
        this.background = background;
    }

    /// Brings `stream` to the listener in the background, and closes it at the end. When there are too
    /// many already, it is closed at once.
    ///
    /// @param from    the local address that the listener sees as the guest's
    /// @param reached runs once the listener has taken it
    /// @param ended   runs once the stream is closed
    void bring(DuplexStream stream, InetAddress from, Runnable reached, Runnable ended) {
        if (!free.tryAcquire()) {
            stream.close();
            ended.run();
            return;
        }
        background.start("guest-stream", () -> {
            try (stream) {
                join(stream, from, reached);
            } catch (IOException broken) {
                // The guest sees its stream end.
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            } finally {
                free.release();
                ended.run();
            }
        });
    }

    private void join(DuplexStream stream, InetAddress from, Runnable reached) throws IOException, InterruptedException {
        // So that somebody who opens streams and says nothing cannot take the places of all others.
        Thread impatience = background.start("impatience", () -> {
            try {
                Thread.sleep(TIME_FOR_GREETING);
                stream.close();
            } catch (InterruptedException greeted) {
                // It came in time.
            }
        });
        DuplexStream greeted;
        try {
            greeted = StreamGreeting.answer(protocol, stream);
        } finally {
            impatience.interrupt();
        }
        try (greeted) {
            joinWithListener(greeted, from, reached);
        }
    }

    private void joinWithListener(DuplexStream stream, InetAddress from, Runnable reached) throws IOException, InterruptedException {
        try (var socket = new Socket()) {
            open.add(socket);
            try {
                if (closed) return;
                socket.bind(new InetSocketAddress(from, 0));
                socket.connect(listener, MILLIS_TO_CONNECT);
                reached.run();
                Plumbing.join(socket, stream, InputStream::transferTo, background);
            } catch (IOException | InterruptedException broken) {
                Closing.cutOff(socket, protocol);
                throw broken;
            } finally {
                open.remove(socket);
            }
        }
    }

    @Override public void close() {
        closed = true;
        open.forEach(socket -> Closing.cutOff(socket, protocol));
    }
}
