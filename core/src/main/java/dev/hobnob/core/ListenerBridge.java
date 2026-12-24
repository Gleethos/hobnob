package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/// The host's side: brings each stream of a guest to the app's listener, as a socket of its own.
final class ListenerBridge implements AutoCloseable {

    private static final int STREAMS = 512;
    private static final Duration TIME_FOR_GREETING = Duration.ofSeconds(15);
    private static final int BYTES_AT_A_TIME = 8192;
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
    /// @param answered runs once the listener has said something on it
    /// @param ended   runs once the stream is closed
    void bring(DuplexStream stream, InetAddress from, Runnable answered, Runnable ended) {
        if (!free.tryAcquire()) {
            stream.close();
            ended.run();
            return;
        }
        background.start("guest-stream", () -> {
            try (stream) {
                join(stream, from, answered);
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

    private void join(DuplexStream stream, InetAddress from, Runnable answered) throws IOException, InterruptedException {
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
            joinWithListener(greeted, stream, from, answered);
        }
    }

    /// @param raw what `stream` is made of, which knows when the guest is gone
    private void joinWithListener(DuplexStream stream, DuplexStream raw, InetAddress from, Runnable answered) throws IOException, InterruptedException {
        try (var socket = new Socket()) {
            open.add(socket);
            try {
                if (closed) return;
                socket.bind(new InetSocketAddress(from, 0));
                socket.connect(listener, MILLIS_TO_CONNECT);
                // A web server that has nothing to say for now would not notice, and the stream would count for the guest for as long.
                // Once the listener has finished, a guest that leaves has just heard everything, and its last words may still be on their way.
                var hasFinished = new AtomicBoolean();
                raw.whenAbandoned(() -> { if (!hasFinished.get()) Closing.cutOff(socket, protocol); });
                Plumbing.join(socket, stream, (fromListener, toGuest) -> {
                    byte[] first = new byte[BYTES_AT_A_TIME];
                    int length = fromListener.read(first);
                    if (length >= 0) {
                        answered.run();
                        toGuest.write(first, 0, length);
                        fromListener.transferTo(toGuest);
                    }
                    hasFinished.set(true);
                }, background);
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
