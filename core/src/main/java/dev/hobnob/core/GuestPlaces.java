package dev.hobnob.core;

import computer.iroh.Connection;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/// The guests of the fast way that are in, for whom there is limited room. A quiet guest keeps its place until somebody
/// else needs it, as a person at the other end may be about to click on something.
final class GuestPlaces {

    private static final int PLACES = 16;
    /// More than the 16 that a guest's door lets through, as the end of one may arrive after the beginning of the next.
    private static final int STREAMS_OF_ONE_GUEST = 32;
    private static final Duration KEPT_WITHOUT_ANY_STREAM = Duration.ofSeconds(30);
    private static final Duration KEPT_AFTER_LAST_STREAM = Duration.ofMinutes(10);

    private final Set<Place> taken = new HashSet<>(); // Guarded by this.

    /// A place for one more guest, or null when there is none. Lets go of the quietest guest when it has to.
    synchronized @Nullable Place take() {
        if (taken.size() == PLACES) {
            long now = System.nanoTime();
            taken.stream().filter(place -> place.isFreeForOthers(now)).max(Comparator.comparingLong(place -> place.quietNanos(now)))
                    .ifPresent(Place::leave);
        }
        if (taken.size() == PLACES) return null;
        var place = new Place();
        taken.add(place);
        return place;
    }

    synchronized void close() { Set.copyOf(taken).forEach(Place::leave); }

    /// Where one guest is, from its first packet until it leaves. Everything in it is guarded by the [GuestPlaces].
    final class Place {

        private @Nullable Connection guest;
        private int openStreams = 0;
        private boolean wasEverUsed = false;
        private long quietSinceNanos = System.nanoTime();

        /// The guest is through the door. False when it has lost its place in the meantime.
        boolean seat(Connection guest) {
            synchronized (GuestPlaces.this) {
                this.guest = guest;
                return taken.contains(this);
            }
        }

        /// False when the guest has too many streams already.
        boolean streamBegins() {
            synchronized (GuestPlaces.this) {
                if (openStreams == STREAMS_OF_ONE_GUEST) return false;
                openStreams++;
                wasEverUsed = true;
                return true;
            }
        }

        void streamEnds() {
            synchronized (GuestPlaces.this) {
                openStreams--;
                quietSinceNanos = System.nanoTime();
            }
        }

        /// Ends the connection of the guest, which hears of it at once.
        void leave() {
            synchronized (GuestPlaces.this) {
                taken.remove(this);
                if (guest == null) return;
                try {
                    guest.close(0, "goodbye".getBytes(StandardCharsets.US_ASCII));
                } catch (Exception gone) {
                    // Then it has left by itself.
                }
            }
        }

        private long quietNanos(long now) { return openStreams > 0 ? 0 : now - quietSinceNanos; }

        private boolean isFreeForOthers(long now) {
            return guest != null && quietNanos(now) >= (wasEverUsed ? KEPT_AFTER_LAST_STREAM : KEPT_WITHOUT_ANY_STREAM).toNanos();
        }
    }
}
