package dev.hobnob.core;

import dev.hobnob.api.Command;
import dev.hobnob.api.Connection;
import dev.hobnob.api.Hobnob;
import dev.hobnob.api.HobnobState;
import dev.hobnob.api.Hosting;
import dev.hobnob.api.Listeners;
import dev.hobnob.api.PeerId;
import dev.hobnob.api.Readiness;
import dev.hobnob.api.Settings;
import dev.hobnob.api.Way;
import org.jspecify.annotations.Nullable;
import sprouts.Association;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/// The one public class behind the interface [Hobnob]: apps get one from [#open], and need nothing else here.
public final class HobnobCore implements Hobnob {

    private static final Association<PeerId, Connection> NO_CONNECTIONS = Association.between(PeerId.class, Connection.class);
    private static final Duration TIME_TO_CLOSE = Duration.ofSeconds(15);

    private final Settings settings;
    private final Background background = new Background();
    private final Watchers watchers = new Watchers();
    private final Transports transports;
    private final Object closing = new Object();
    private final Object lock = new Object();
    // Everything below is guarded by the lock.
    private final Map<PeerId, Visit> visits = new HashMap<>(); // Also those that are just ending.
    private HobnobState state;
    private @Nullable Reception latestReception; // It may be closed, or closing.
    private boolean closed;

    private HobnobCore(Settings settings) {
        this.settings = settings;
        this.transports = Transports.of(settings, background);
        this.state = new HobnobState(settings.identity().peerId(), new Hosting.Off(), NO_CONNECTIONS);
    }

    /// A new Hobnob, which does nothing until it is [told][Hobnob#tell] to. Opening one does not touch the network.
    ///
    /// Only one Hobnob at a time can host with the same identity. With two, guests get to either of them.
    public static Hobnob open(Settings settings) { return new HobnobCore(settings); }

    @Override public HobnobState state() {
        synchronized (lock) {
            return state;
        }
    }

    @Override public Subscription watch(Runnable whenChanged) { return watchers.add(whenChanged); }

    @Override public void tell(Command command) {
        synchronized (lock) {
            if (closed) return;
            switch (command) {
                case Command.Connect(var host) -> connect(host);
                case Command.Disconnect(var host) -> disconnect(host);
                case Command.StartHosting(var listeners) -> startHosting(listeners);
                case Command.StopHosting() -> stopHosting();
            }
        }
    }

    private void connect(PeerId host) {
        boolean isGoingOn = switch (state.connectionTo(host).orElse(null)) {
            case Connection.Connecting _, Connection.Connected _ -> true;
            case Connection.Unreachable _, Connection.Lost _ -> false;
            case null -> false;
        };
        if (isGoingOn) return;
        change(new HobnobState(state.self(), state.hosting(), state.connections().put(host, new Connection.Connecting(Way.FAST))));
        visits.put(host, new Visit(host, visits.get(host), transports, settings.protocol(), background, this::visitGoesOn, this::visitEnded));
    }

    private void visitGoesOn(Visit visit, Connection connection) {
        synchronized (lock) {
            // It may have been cancelled, and even followed by another one, in the meantime.
            if (visits.get(visit.host()) != visit || state.connectionTo(visit.host()).isEmpty()) return;
            change(new HobnobState(state.self(), state.hosting(), state.connections().put(visit.host(), connection)));
        }
    }

    private void visitEnded(Visit visit) {
        synchronized (lock) {
            visits.remove(visit.host(), visit);
        }
    }

    private void disconnect(PeerId host) {
        if (state.connectionTo(host).isEmpty()) return;
        change(new HobnobState(state.self(), state.hosting(), state.connections().remove(host)));
        Visit visit = visits.get(host);
        if (visit != null) visit.cancel();
    }

    private void startHosting(Listeners listeners) {
        if (state.hosting() instanceof Hosting.On on && on.listeners().equals(listeners)) return;
        Reception before = latestReception;
        var reception = new Reception(listeners, this::wayInChanged);
        latestReception = reception;
        var preparing = new Readiness.Preparing();
        change(new HobnobState(state.self(), new Hosting.On(listeners, preparing, preparing), state.connections()));
        background.start("reception", () -> reception.openAfter(before, transports));
    }

    private void wayInChanged(Reception reception, UnaryOperator<Hosting.On> change) {
        synchronized (lock) {
            // It may have ended, and even been followed by another one, in the meantime.
            if (latestReception != reception || !(state.hosting() instanceof Hosting.On hosting)) return;
            Hosting.On changed = change.apply(hosting);
            if (!changed.equals(hosting)) change(new HobnobState(state.self(), changed, state.connections()));
        }
    }

    private void stopHosting() {
        if (latestReception == null || state.hosting() instanceof Hosting.Off) return;
        change(new HobnobState(state.self(), new Hosting.Off(), state.connections()));
        background.start("reception", latestReception::close);
    }

    private void change(HobnobState next) {
        state = next;
        watchers.stateChanged();
    }

    @Override public void close() {
        // Whoever closes it a second time waits here until the first one is done.
        synchronized (closing) {
            Reception reception;
            synchronized (lock) {
                if (closed) return;
                closed = true;
                visits.values().forEach(Visit::cancel);
                reception = latestReception;
                change(new HobnobState(state.self(), new Hosting.Off(), NO_CONNECTIONS));
            }
            if (reception != null) reception.close();
            background.awaitEnd(TIME_TO_CLOSE);
            transports.close();
        }
    }
}
