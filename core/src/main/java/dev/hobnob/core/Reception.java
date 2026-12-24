package dev.hobnob.core;

import dev.hobnob.api.Hosting;
import dev.hobnob.api.Listeners;
import dev.hobnob.api.Readiness;
import org.jspecify.annotations.Nullable;

import java.util.function.BiConsumer;

/// The time from [dev.hobnob.api.Command.StartHosting] until the hosting ends: both ways in, and how they are.
final class Reception {

    private final Listeners listeners;
    private final BiConsumer<Reception, Hosting.On> report;
    private final Object readinessLock = new Object();
    private Hosting.On hosting; // Guarded by the readiness lock.
    private State state = new State.New(); // Guarded by this.

    private sealed interface State {
        record New() implements State {}
        record Open(Way.Entrance fastWay, Way.Entrance slowWay) implements State {}
        record Closed() implements State {}
    }

    /// @param report hears each time that one of the ways in changes, one call at a time
    Reception(Listeners listeners, BiConsumer<Reception, Hosting.On> report) {
        this.listeners = listeners;
        this.report = report;
        this.hosting = new Hosting.On(listeners, new Readiness.Preparing(), new Readiness.Preparing());
    }

    /// How it is now.
    Hosting.On hosting() {
        synchronized (readinessLock) {
            return hosting;
        }
    }

    /// Opens both ways in, but only after `before` is closed, as both are under the same identity. Does
    /// nothing when this was closed already.
    void openAfter(@Nullable Reception before, Ways ways) {
        if (before != null) before.close();
        synchronized (this) {
            if (!(state instanceof State.New)) return;
            state = new State.Open(
                    ways.fast().letGuestsIn(listeners.recognizable(),
                            readiness -> tell(readiness, true)),
                    ways.slow().letGuestsIn(listeners.anonymous(),
                            readiness -> tell(readiness, false)));
        }
    }

    private void tell(Readiness readiness, boolean isFastWay) {
        synchronized (readinessLock) {
            hosting = isFastWay ? new Hosting.On(listeners, readiness, hosting.slowWay()) : new Hosting.On(listeners, hosting.fastWay(), readiness);
            report.accept(this, hosting);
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
