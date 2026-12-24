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
/// When there is no place, the next socket waits for one, and whoever has waited for the longest time is the first to get one. HTTP clients like to open a socket for each
/// request, and know nothing of the limit. They also keep it after its request was answered, for one that may come later. Meanwhile others may have its place.
final class DoorPlaces implements AutoCloseable {

    private static final int PLACES = 16;
    private static final Duration PATIENCE_WITH_HOST = Duration.ofSeconds(30);
    private static final Duration PATIENCE_OF_APP = Duration.ofSeconds(30);
    private static final Duration BETWEEN_LOOKS = Duration.ofSeconds(1);

    private final Set<Place> taken = new HashSet<>();
    /// The places that nobody could have yet, the one that is wanted for the longest time first.
    private final Queue<Place> wanted = new ArrayDeque<>();
    private boolean isClosed = false;

    /// Waits for a place when there is none, but not for ever.
    ///
    /// @throws NoPlace     when that takes too long
    /// @throws IOException when the door is closed
    Place take() throws IOException, InterruptedException {
        var place = new Place();
        @Nullable Place other;
        synchronized (this) {
            wanted.add(place);
            try {
                long deadline = System.nanoTime() + PATIENCE_OF_APP.toNanos();
                while (isClosed || wanted.peek() != place || !isRoom()) {
                    if (isClosed) throw new IOException("the door is closed");
                    long left = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
                    if (left <= 0) throw new NoPlace();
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

    /// Nobody gets a place from now on.
    @Override public synchronized void close() {
        isClosed = true;
        notifyAll();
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

        /// Ends the socket. It is there while others may have the place when nothing has been heard of the host for `patience`.
        private @Nullable Runnable ending = null;
        private Duration patience = PATIENCE_WITH_HOST;
        private volatile long lastHeardOf = System.nanoTime();

        private Place() {}

        /// The app sends no more on this socket.
        ///
        /// @param ending ends the socket, when another one needs the place
        void onlyWaits(Runnable ending) { onlyWaits(ending, PATIENCE_WITH_HOST); }

        /// @param patience how long the host may say nothing before another socket gets the place
        void onlyWaits(Runnable ending, Duration patience) {
            synchronized (DoorPlaces.this) {
                if (this.ending == null) letGo(ending, patience);
            }
        }

        /// Everything that was asked on this socket has been answered.
        ///
        /// @param ending runs when another socket has got the place
        void rests(Runnable ending) {
            synchronized (DoorPlaces.this) {
                letGo(ending, Duration.ZERO);
                DoorPlaces.this.notifyAll();
            }
        }

        private void letGo(Runnable ending, Duration patience) {
            this.lastHeardOf = System.nanoTime();
            this.ending = ending;
            this.patience = patience;
        }

        /// The app sends something again.
        ///
        /// @return whether the socket still has the place. After a rest, those who have waited for one come first
        boolean goesOn() {
            synchronized (DoorPlaces.this) {
                if (ending != null && !wanted.isEmpty()) close();
                if (!taken.contains(this)) return false;
                ending = null;
                return true;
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

        private boolean isFreeForOthers(long now) { return ending != null && now - lastHeardOf >= patience.toNanos(); }
    }
}
