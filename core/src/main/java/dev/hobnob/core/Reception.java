package dev.hobnob.core;

import dev.hobnob.api.Hosting;
import dev.hobnob.api.Listeners;
import org.jspecify.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/// The time from [dev.hobnob.api.Command.StartHosting] until the hosting ends, with both ways in.
final class Reception {

    private final Listeners listeners;
    private final BiConsumer<Reception, UnaryOperator<Hosting.On>> report;
    private State state = new State.New(); // Guarded by this.

    private sealed interface State {
        record New() implements State {}
        record Open(Transport.Entrance fastWay, Transport.Entrance slowWay) implements State {}
        record Closed() implements State {}
    }

    /// @param report hears each time that one of the ways in changes, and how that changes the [Hosting.On]
    Reception(Listeners listeners, BiConsumer<Reception, UnaryOperator<Hosting.On>> report) {
        this.listeners = listeners;
        this.report = report;
    }

    /// Opens both ways in, but only after `before` is closed, as both are under the same identity. Does
    /// nothing when this was closed already.
    void openAfter(@Nullable Reception before, Transports transports) {
        if (before != null) before.close();
        synchronized (this) {
            if (!(state instanceof State.New)) return;
            state = new State.Open(
                    transports.fast().letGuestsIn(listeners.fastWay(),
                            readiness -> report.accept(this, now -> new Hosting.On(now.listeners(), readiness, now.slowWay()))),
                    transports.slow().letGuestsIn(listeners.slowWay(),
                            readiness -> report.accept(this, now -> new Hosting.On(now.listeners(), now.fastWay(), readiness))));
        }
    }

    /// Closes both ways in. Whoever calls this waits until no guest comes in any more, also when somebody else closes it.
    synchronized void close() {
        if (state instanceof State.Open(var fastWay, var slowWay)) {
            fastWay.close();
            slowWay.close();
        }
        state = new State.Closed();
    }
}
