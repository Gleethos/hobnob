package dev.hobnob.core;

import dev.hobnob.api.HobnobConnection;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobProtocol;
import dev.hobnob.api.HobnobWay;
import dev.hobnob.api.HobnobTrouble;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/// One time that this peer is a guest: from [dev.hobnob.api.HobnobCommand.Connect] until the connection ends, or
/// turns out to be impossible.
final class Visit {

    private static final Duration TIME_FOR_EARLIER_VISIT_TO_END = Duration.ofSeconds(3);

    private final HobnobPeerId host;
    private final Transports transports;
    private final HobnobProtocol protocol;
    private final Background background;
    private final BiConsumer<Visit, HobnobConnection> report;
    private final Thread thread;

    /// @param earlier an earlier visit to the same host that may still be ending. This one waits for that, as
    ///                the host takes both for the same guest
    /// @param report  hears how it goes, but not when the visit was cancelled
    /// @param ended   runs at the end, however it came
    Visit(HobnobPeerId host, @Nullable Visit earlier, Transports transports, HobnobProtocol protocol, Background background,
          BiConsumer<Visit, HobnobConnection> report, Consumer<Visit> ended) {
        this.host = host;
        this.transports = transports;
        this.protocol = protocol;
        this.background = background;
        this.report = report;
        this.thread = background.start("visit", () -> {
            try {
                if (earlier != null) earlier.thread.join(TIME_FOR_EARLIER_VISIT_TO_END);
                go();
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } finally {
                ended.accept(this);
            }
        });
    }

    HobnobPeerId host() { return host; }

    /// Ends the visit. Nothing is reported any more, except by somebody who was just about to.
    void cancel() { thread.interrupt(); }

    private void go() throws InterruptedException {
        try {
            goAndStay(transports.fast(), HobnobWay.FAST);
        } catch (CannotReach fast) {
            if (fast.trouble().kind() == HobnobTrouble.Kind.OTHER_PROTOCOL) {
                // Nothing was in the way, so another way leads to the same answer.
                var notTried = new HobnobTrouble(HobnobTrouble.Kind.OTHER_PROTOCOL, "not tried, as the host has answered on the fast way");
                report.accept(this, new HobnobConnection.Unreachable(fast.trouble(), notTried));
                return;
            }
            if (transports.slow().isAvailable()) report.accept(this, new HobnobConnection.Connecting(HobnobWay.SLOW));
            try {
                goAndStay(transports.slow(), HobnobWay.SLOW);
            } catch (CannotReach slow) {
                report.accept(this, new HobnobConnection.Unreachable(fast.trouble(), slow.trouble()));
            }
        }
    }

    private void goAndStay(Transport transport, HobnobWay way) throws CannotReach, InterruptedException {
        try (Door door = openDoorTo(transport.reach(host))) {
            report.accept(this, new HobnobConnection.Connected(door.address(), way));
            door.awaitEndOfLink();
        }
        report.accept(this, new HobnobConnection.Lost());
    }

    private Door openDoorTo(Link link) throws CannotReach {
        try {
            return new Door(link, protocol, background);
        } catch (IOException noPort) {
            link.close();
            throw new CannotReach(HobnobTrouble.Kind.FAILED, "no local port for the connection: " + noPort.getMessage());
        }
    }
}
