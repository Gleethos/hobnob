package dev.hobnob.core;

import dev.hobnob.api.HobnobHosting;
import dev.hobnob.api.HobnobListeners;
import org.jspecify.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/// The time from [dev.hobnob.api.HobnobCommand.StartHosting] until the hosting ends, with both ways in.
final class Reception {

    private final HobnobListeners listeners;
    private final BiConsumer<Reception, UnaryOperator<HobnobHosting.On>> report;
    private State state; // Guarded by this.

    private sealed interface State {
        /// @param before the one that this one follows, and which may still be open
        record New(@Nullable Reception before) implements State {}
        record Open(Transport.Entrance fastWay, Transport.Entrance slowWay) implements State {}
        record Closed() implements State {}
    }

    /// @param before the hosting that this one follows, if there was any
    /// @param report hears each time that one of the ways in changes, and how that changes the [HobnobHosting.On]
    Reception(HobnobListeners listeners, @Nullable Reception before, BiConsumer<Reception, UnaryOperator<HobnobHosting.On>> report) {
        this.listeners = listeners;
        this.state = new State.New(before);
        this.report = report;
    }

    /// Opens both ways in, but only after the hosting before is closed, as both are under the same peer id. Does
    /// nothing when this was closed already.
    synchronized void open(Transports transports) {
        if (!(state instanceof State.New(var before))) return;
        if (before != null) before.close();
        state = new State.Open(
                transports.fast().letGuestsIn(listeners.fastWay(),
                        readiness -> report.accept(this, now -> new HobnobHosting.On(now.listeners(), readiness, now.slowWay()))),
                transports.slow().letGuestsIn(listeners.slowWay(),
                        readiness -> report.accept(this, now -> new HobnobHosting.On(now.listeners(), now.fastWay(), readiness))));
    }

    /// Closes both ways in, and those of the hosting before if they still are open. Whoever calls this waits until no
    /// guest comes in any more, also when somebody else closes it.
    synchronized void close() {
        switch (state) {
            case State.New(var before) -> {
                if (before != null) before.close();
            }
            case State.Open(var fastWay, var slowWay) -> {
                fastWay.close();
                slowWay.close();
            }
            case State.Closed() -> {}
        }
        state = new State.Closed();
    }
}
