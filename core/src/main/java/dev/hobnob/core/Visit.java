package dev.hobnob.core;

import dev.hobnob.api.Connection;
import dev.hobnob.api.PeerId;
import dev.hobnob.api.Protocol;
import dev.hobnob.api.Speed;
import dev.hobnob.api.Trouble;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/// One time that this peer is a guest: from [dev.hobnob.api.Command.Connect] until the connection ends, or
/// turns out to be impossible.
final class Visit {

    private static final Duration TIME_FOR_EARLIER_VISIT_TO_END = Duration.ofSeconds(3);

    private final PeerId host;
    private final Ways ways;
    private final Protocol protocol;
    private final Background background;
    private final BiConsumer<Visit, Connection> report;
    private final Thread thread;

    /// @param earlier an earlier visit to the same host that may still be ending. This one waits for that, as
    ///                the host takes both for the same guest
    /// @param report  hears how it goes, but not when the visit was cancelled
    /// @param ended   runs at the end, however it came
    Visit(PeerId host, @Nullable Visit earlier, Ways ways, Protocol protocol, Background background,
          BiConsumer<Visit, Connection> report, Consumer<Visit> ended) {
        this.host = host;
        this.ways = ways;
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

    PeerId host() { return host; }

    /// Ends the visit. Nothing is reported any more, except by somebody who was just about to.
    void cancel() { thread.interrupt(); }

    private void go() throws InterruptedException {
        try {
            goAndStay(ways.fast(), Speed.FAST);
        } catch (CannotReach fast) {
            report.accept(this, new Connection.Connecting(Speed.SLOW));
            try {
                goAndStay(ways.slow(), Speed.SLOW);
            } catch (CannotReach slow) {
                report.accept(this, new Connection.Unreachable(fast.trouble(), slow.trouble()));
            }
        }
    }

    private void goAndStay(Way way, Speed speed) throws CannotReach, InterruptedException {
        try (Door door = openDoorTo(way.reach(host))) {
            report.accept(this, new Connection.Connected(door.address(), speed));
            door.awaitEndOfLink();
        }
        report.accept(this, new Connection.Lost());
    }

    private Door openDoorTo(Link link) throws CannotReach {
        try {
            return new Door(link, protocol, background);
        } catch (IOException noPort) {
            link.close();
            throw new CannotReach(Trouble.Kind.FAILED, "no local port for the connection: " + noPort.getMessage());
        }
    }
}
