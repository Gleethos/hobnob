package dev.hobnob.core;

import computer.iroh.BiStream;
import computer.iroh.Connection;
import computer.iroh.Endpoint;
import computer.iroh.Incoming;
import dev.hobnob.api.HobnobPeerSecret;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobTrouble;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/// Lets guests in through Iroh: an endpoint under the host's peer id, that is opened again when it fails.
final class IrohEntrance implements Transport.Entrance {

    private static final Duration TIME_TO_OPEN = Duration.ofSeconds(3);
    private static final Duration TIME_TO_BE_FINDABLE = Duration.ofSeconds(10);
    private static final Duration PAUSE_BETWEEN_CHECKS = Duration.ofSeconds(5);
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);
    private static final Duration TIME_FOR_HANDSHAKE = Duration.ofSeconds(5);
    private static final Duration TIME_TO_CLOSE = Duration.ofSeconds(5);

    private final HobnobPeerSecret secret;
    private final IrohEndpoints endpoints;
    private final GuestAddresses guestAddresses;
    private final Background background;
    private final Consumer<HobnobReadiness> report;
    private final ListenerBridge bridge;
    private final GuestPlaces places = new GuestPlaces();
    private final Thread keeper;

    IrohEntrance(HobnobPeerSecret secret, IrohEndpoints endpoints, InetSocketAddress listener, GuestAddresses guestAddresses,
                 Background background, Consumer<HobnobReadiness> report) {
        this.secret = secret;
        this.endpoints = endpoints;
        this.guestAddresses = guestAddresses;
        this.background = background;
        this.report = report;
        this.bridge = new ListenerBridge(listener, endpoints.protocol(), background);
        this.keeper = background.start("iroh-entrance", this::keepOpen);
    }

    private void keepOpen() {
        try {
            guestAddresses.requireUsable();
            while (true) {
                report.accept(new HobnobReadiness.TryingAgain(openUntilItFails()));
                Thread.sleep(PAUSE_AFTER_FAILURE);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (IOException noAddresses) {
            report.accept(new HobnobReadiness.Unavailable(new HobnobTrouble(HobnobTrouble.Kind.UNAVAILABLE, IrohCall.reason(noAddresses))));
        } catch (LinkageError missing) {
            report.accept(new HobnobReadiness.Unavailable(new HobnobTrouble(HobnobTrouble.Kind.UNAVAILABLE, "Iroh unavailable: " + IrohCall.reason(missing))));
        }
    }

    private HobnobTrouble openUntilItFails() throws InterruptedException {
        Endpoint endpoint = null;
        AutoCloseable announcement = null;
        Thread reporter = null;
        try {
            endpoint = endpoints.open(secret.bytes(), TIME_TO_OPEN);
            announcement = endpoints.world().announce(secret.peerId(), endpoint.boundSockets());
            Endpoint opened = endpoint;
            reporter = background.start("iroh-readiness", () -> reportWhetherFindable(opened));
            acceptGuests(endpoint);
            return new HobnobTrouble(HobnobTrouble.Kind.FAILED, "Iroh stopped accepting");
        } catch (InterruptedException closing) {
            throw closing;
        } catch (TimeoutException late) {
            return new HobnobTrouble(HobnobTrouble.Kind.TIMED_OUT, "Iroh could not start in time");
        } catch (Exception failed) {
            return new HobnobTrouble(HobnobTrouble.Kind.FAILED, "Iroh could not start: " + IrohCall.reason(failed));
        } finally {
            if (reporter != null) {
                reporter.interrupt();
                Background.awaitEnd(reporter, TIME_TO_CLOSE);
            }
            Closing.quietly(announcement);
            if (endpoint != null) IrohEndpoints.close(endpoint);
            places.close();
        }
    }

    /// Guests that know where the host is get in also before others can find it.
    private void reportWhetherFindable(Endpoint endpoint) {
        try {
            while (true) {
                try {
                    endpoints.world().awaitFindable(endpoint, TIME_TO_BE_FINDABLE);
                    report.accept(new HobnobReadiness.Ready());
                } catch (TimeoutException offline) {
                    report.accept(new HobnobReadiness.TryingAgain(new HobnobTrouble(HobnobTrouble.Kind.TIMED_OUT, "Iroh reaches none of its servers")));
                }
                Thread.sleep(PAUSE_BETWEEN_CHECKS);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (Exception broken) {
            // Then accepting guests fails too, and that is reported.
        }
    }

    private void acceptGuests(Endpoint endpoint) throws Exception {
        for (Incoming guest; (guest = IrohCall.<Incoming>await(endpoint::acceptNext)) != null; ) {
            Incoming incoming = guest;
            GuestPlaces.Place place = places.take();
            if (place == null) Closing.quietly(incoming);
            else background.start("guest", () -> {
                try {
                    receive(incoming, place);
                } finally {
                    place.leave();
                }
            });
        }
    }

    private void receive(Incoming incoming, GuestPlaces.Place place) {
        try (incoming;
             var accepting = Objects.requireNonNull(IrohCall.await(incoming::accept, TIME_FOR_HANDSHAKE));
             var guest = Objects.requireNonNull(IrohCall.await(accepting::connect, TIME_FOR_HANDSHAKE))) {
            if (place.seat(guest)) acceptStreams(guest, place, addressOf(guest));
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (Exception ended) {
            // This guest is gone. The others stay.
        }
    }

    private InetAddress addressOf(Connection guest) {
        try (var id = guest.remoteId()) {
            return guestAddresses.of(HobnobPeerId.of(id.toBytes()));
        }
    }

    /// Goes on until the guest leaves, or has to.
    private void acceptStreams(Connection guest, GuestPlaces.Place place, InetAddress from) throws Exception {
        for (BiStream next; (next = IrohCall.<BiStream>await(guest::acceptBi)) != null; ) {
            var stream = new IrohStream(next, place::isHeardOf);
            if (place.streamBegins()) bridge.bring(stream, from, place::reachesListener, place::streamEnds);
            else stream.close();
        }
    }

    @Override public void close() {
        bridge.close();
        keeper.interrupt();
        Background.awaitEnd(keeper, TIME_TO_CLOSE);
    }
}
