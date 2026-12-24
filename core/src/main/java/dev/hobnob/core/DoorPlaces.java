package dev.hobnob.core;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;

/// The places for the sockets of the app at its [Door], of which there are only a few.
///
/// A socket on which the app has finished sending keeps its place, as the host may still answer. But one that the app has closed looks the
/// same from here until something is sent to it. So when the app needs a place for another socket, one that waits for a silent host is
/// let go. Otherwise a host that never says anything could shut the door by and by.
///
/// When there is no place, the next socket waits for one. HTTP clients like to open one for each request, and know nothing of the limit.
final class DoorPlaces {

    private static final int PLACES = 16;
    private static final Duration PATIENCE_WITH_HOST = Duration.ofSeconds(30);

    private static final Duration PATIENCE_OF_APP = Duration.ofSeconds(30);
    private static final Duration BETWEEN_LOOKS = Duration.ofSeconds(1);

    private final Set<Place> taken = new HashSet<>();
    /// The places that nobody could have yet, the one that is wanted for the longest time first.
    private final Queue<Place> wanted = new ArrayDeque<>();

    /// Waits for a place when there is none.
    ///
    /// @throws IOException when that takes too long
    Place take() throws IOException, InterruptedException {
        var place = new Place();
        @Nullable Place other;
        synchronized (this) {
            wanted.add(place);
            try {
                long deadline = System.nanoTime() + PATIENCE_OF_APP.toNanos();
                while (wanted.peek() != place || !isRoom()) {
                    long left = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
                    if (left <= 0) throw new IOException("the app has too many sockets open");
                    // Nobody tells when a place becomes free for others by waiting.
                    wait(Math.min(left, BETWEEN_LOOKS.toMillis()));
                }
                other = taken.size() < PLACES ? null : longestWaiting().orElseThrow();
                if (other != null) taken.remove(other);
                taken.add(place);
            } finally {
                wanted.remove(place);
                notifyAll();
            }
        }
        if (other != null && other.ending != null) other.ending.run();
        return place;
    }

    private boolean isRoom() { return taken.size() < PLACES || longestWaiting().isPresent(); }

    private Optional<Place> longestWaiting() {
        long now = System.nanoTime();
        return taken.stream()
                .filter(place -> place.isFreeForOthers(now))
                .min(Comparator.comparingLong(place -> place.lastHeardOf - now));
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
                DoorPlaces.this.notifyAll();
            }
        }

        private boolean isFreeForOthers(long now) { return ending != null && now - lastHeardOf >= PATIENCE_WITH_HOST.toNanos(); }
    }
}
