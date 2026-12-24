package dev.hobnob.core;

import computer.iroh.BiStream;
import computer.iroh.Connection;
import computer.iroh.Endpoint;
import computer.iroh.Incoming;
import dev.hobnob.api.Identity;
import dev.hobnob.api.PeerId;
import dev.hobnob.api.Readiness;
import dev.hobnob.api.Trouble;
import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/// Lets guests in through Iroh: an endpoint under the host's identity, that is opened again when it fails.
final class IrohEntrance implements Way.Entrance {

    private static final int GUESTS = 16;
    private static final Duration TIME_TO_OPEN = Duration.ofSeconds(3);
    private static final Duration TIME_TO_BE_FINDABLE = Duration.ofSeconds(10);
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);
    private static final Duration TIME_FOR_HANDSHAKE = Duration.ofSeconds(5);
    private static final Duration TIME_FOR_FIRST_STREAM = Duration.ofSeconds(30);
    private static final Duration TIME_WITHOUT_STREAMS = Duration.ofMinutes(10);
    private static final Duration TIME_TO_CLOSE = Duration.ofSeconds(5);

    private final Identity identity;
    private final IrohEndpoints endpoints;
    private final GuestAddresses guestAddresses;
    private final Background background;
    private final Consumer<Readiness> report;
    private final ListenerBridge bridge;
    private final Semaphore freeForGuests = new Semaphore(GUESTS);
    private final Set<Connection> guests = ConcurrentHashMap.newKeySet();
    private final Thread keeper;

    IrohEntrance(Identity identity, IrohEndpoints endpoints, InetSocketAddress listener, GuestAddresses guestAddresses,
                 Background background, Consumer<Readiness> report) {
        this.identity = identity;
        this.endpoints = endpoints;
        this.guestAddresses = guestAddresses;
        this.background = background;
        this.report = report;
        this.bridge = new ListenerBridge(listener, endpoints.protocol(), background);
        this.keeper = background.start("iroh-entrance", this::keepOpen);
    }

    private void keepOpen() {
        try {
            while (true) {
                report.accept(new Readiness.TryingAgain(openUntilItFails()));
                Thread.sleep(PAUSE_AFTER_FAILURE);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (LinkageError missing) {
            report.accept(new Readiness.Unavailable(new Trouble(Trouble.Kind.UNAVAILABLE, "Iroh unavailable: " + IrohCall.reason(missing))));
        }
    }

    private Trouble openUntilItFails() throws InterruptedException {
        Endpoint endpoint = null;
        AutoCloseable announcement = null;
        Thread reporter = null;
        try {
            endpoint = endpoints.open(identity.secret(), TIME_TO_OPEN);
            announcement = endpoints.world().announce(identity.peerId(), endpoint.boundSockets());
            Endpoint opened = endpoint;
            reporter = background.start("iroh-readiness", () -> reportWhenFindable(opened));
            acceptGuests(endpoint);
            return new Trouble(Trouble.Kind.FAILED, "Iroh stopped accepting");
        } catch (InterruptedException closing) {
            throw closing;
        } catch (TimeoutException late) {
            return new Trouble(Trouble.Kind.TIMED_OUT, "Iroh could not start in time");
        } catch (Exception failed) {
            return new Trouble(Trouble.Kind.FAILED, "Iroh could not start: " + IrohCall.reason(failed));
        } finally {
            if (reporter != null) {
                reporter.interrupt();
                Background.awaitEnd(reporter, TIME_TO_CLOSE);
            }
            Closing.quietly(announcement);
            if (endpoint != null) IrohEndpoints.close(endpoint);
            guests.forEach(Closing::quietly);
        }
    }

    /// Guests that know the host's address already get in before that.
    private void reportWhenFindable(Endpoint endpoint) {
        while (true) {
            try {
                endpoints.world().awaitFindable(endpoint, TIME_TO_BE_FINDABLE);
                report.accept(new Readiness.Ready());
                return;
            } catch (TimeoutException offline) {
                report.accept(new Readiness.TryingAgain(new Trouble(Trouble.Kind.TIMED_OUT, "Iroh reached none of its servers yet")));
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception broken) {
                // Then accepting guests fails too, and that is reported.
                return;
            }
        }
    }

    private void acceptGuests(Endpoint endpoint) throws Exception {
        for (Incoming guest; (guest = IrohCall.<Incoming>await(endpoint::acceptNext)) != null; ) {
            Incoming incoming = guest;
            if (freeForGuests.tryAcquire()) background.start("guest", () -> {
                try {
                    receive(incoming);
                } finally {
                    freeForGuests.release();
                }
            });
            else Closing.quietly(incoming);
        }
    }

    private void receive(Incoming incoming) {
        try (incoming;
             var accepting = Objects.requireNonNull(IrohCall.await(incoming::accept, TIME_FOR_HANDSHAKE));
             var guest = Objects.requireNonNull(IrohCall.await(accepting::connect, TIME_FOR_HANDSHAKE))) {
            guests.add(guest);
            try {
                acceptStreams(guest, addressOf(guest));
            } finally {
                guests.remove(guest);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (Exception ended) {
            // This guest is gone. The others stay.
        }
    }

    private InetAddress addressOf(Connection guest) {
        try (var id = guest.remoteId()) {
            return guestAddresses.of(PeerId.of(id.toBytes()));
        }
    }

    /// Lets go of a guest that opens no stream for long, as there is room for only a few. It stays for as long
    /// as one of its streams is open.
    private void acceptStreams(Connection guest, InetAddress from) throws Exception {
        var open = new AtomicInteger();
        Duration idleTime = TIME_FOR_FIRST_STREAM;
        IrohCall<BiStream> next = IrohCall.start(guest::acceptBi);
        try {
            while (true) {
                @Nullable BiStream stream;
                try {
                    stream = next.await(idleTime);
                } catch (TimeoutException idle) {
                    if (open.get() > 0) continue;
                    return;
                }
                if (stream == null) return;
                open.incrementAndGet();
                bridge.bring(new IrohStream(stream), from, open::decrementAndGet);
                idleTime = TIME_WITHOUT_STREAMS;
                next = IrohCall.start(guest::acceptBi);
            }
        } finally {
            next.abandon();
        }
    }

    @Override public void close() {
        bridge.close();
        keeper.interrupt();
        Background.awaitEnd(keeper, TIME_TO_CLOSE);
    }
}
