package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.net.Socket;
import java.time.Duration;

/// Ends the socket to the app's listener when its guest has left before the listener was finished. A web server that has nothing
/// to say for now would not notice otherwise, and the stream would count for the guest for as long.
///
/// The guest's last words may still be on their way, such as "save and quit". So the listener gets everything first.
final class Departure implements Plumbing.Listening {

    private static final Duration PATIENCE_WITH_LISTENER = Duration.ofSeconds(30);
    private static final Duration PAUSE_BETWEEN_CHECKS = Duration.ofSeconds(1);

    private final Socket socket;
    private final HobnobProtocol protocol;
    private final Background background;
    private boolean hasGuestLeft = false; // Guarded by this, like the next two.
    private boolean hasListenerFinished = false;
    private boolean isAllPassedOn = false;
    private volatile long lastProgress = System.nanoTime();

    Departure(Socket socket, HobnobProtocol protocol, Background background) {
        this.socket = socket;
        this.protocol = protocol;
        this.background = background;
    }

    /// The listener has said everything. A guest that leaves after that has just heard it all.
    synchronized void listenerHasFinished() { hasListenerFinished = true; }

    /// The guest wants no more of what the listener says.
    void guestLeaves() {
        synchronized (this) {
            hasGuestLeft = true;
            endWhenOver();
            if (hasListenerFinished || isAllPassedOn) return;
        }
        lastProgress = System.nanoTime();
        background.start("last-words", this::giveUpWhenStuck);
    }

    @Override public void somePassedOn() { lastProgress = System.nanoTime(); }

    @Override public synchronized void allPassedOn() {
        isAllPassedOn = true;
        endWhenOver();
    }

    /// Closes the socket in the normal way, so that a listener that is silent can still read what waits for it. One that talks on may lose that, as with any socket.
    private void endWhenOver() {
        if (hasGuestLeft && isAllPassedOn && !hasListenerFinished) Closing.quietly(socket);
    }

    /// So that a listener that reads nothing cannot hold the stream for ever.
    private void giveUpWhenStuck() {
        try {
            while (!isOver()) {
                if (System.nanoTime() - lastProgress > PATIENCE_WITH_LISTENER.toNanos()) Closing.cutOff(socket, protocol);
                Thread.sleep(PAUSE_BETWEEN_CHECKS);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized boolean isOver() { return isAllPassedOn || socket.isClosed(); }
}
