package dev.hobnob.core;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/// The places for the sockets of the app at its [Door], of which there are only a few.
///
/// A socket on which the app has finished sending keeps its place, as the host may still answer. But one that the app has closed looks the
/// same from here until something is sent to it. So when the app needs a place for another socket, one that waits for a silent host is
/// let go. Otherwise a host that never says anything could shut the door by and by.
final class DoorPlaces {

    private static final int PLACES = 16;
    private static final Duration PATIENCE_WITH_HOST = Duration.ofSeconds(30);

    private final Set<Place> taken = new HashSet<>();

    /// @throws IOException when the app uses all of them
    Place take() throws IOException {
        @Nullable Runnable ending = null;
        var place = new Place();
        synchronized (this) {
            if (taken.size() == PLACES) {
                Place other = longestWaiting();
                taken.remove(other);
                ending = other.ending;
            }
            taken.add(place);
        }
        if (ending != null) ending.run();
        return place;
    }

    private Place longestWaiting() throws IOException {
        long now = System.nanoTime();
        return taken.stream()
                .filter(place -> place.isFreeForOthers(now))
                .min(Comparator.comparingLong(place -> place.lastHeardOf - now))
                .orElseThrow(() -> new IOException("the app has too many sockets open"));
    }

    /// The place of one socket, until it is closed. What changes in it is guarded by the [DoorPlaces].
    final class Place implements AutoCloseable {

        /// Ends the socket. It is there once the app has finished sending, and only waits for the host.
        private @Nullable Runnable ending = null;
        private volatile long lastHeardOf = System.nanoTime();

        private Place() {}

        /// The app sends no more on this socket.
        ///
        /// @param ending ends the socket, when another one needs the place
        void onlyWaits(Runnable ending) {
            synchronized (DoorPlaces.this) {
                lastHeardOf = System.nanoTime();
                this.ending = ending;
            }
        }

        /// The host said something on this socket.
        void isHeardOf() { lastHeardOf = System.nanoTime(); }

        @Override public void close() {
            synchronized (DoorPlaces.this) {
                taken.remove(this);
            }
        }

        private boolean isFreeForOthers(long now) { return ending != null && now - lastHeardOf >= PATIENCE_WITH_HOST.toNanos(); }
    }
}
