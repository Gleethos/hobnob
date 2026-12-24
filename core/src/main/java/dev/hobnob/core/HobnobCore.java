package dev.hobnob.core;

import dev.hobnob.api.HobnobCommand;
import dev.hobnob.api.HobnobConnection;
import dev.hobnob.api.Hobnob;
import dev.hobnob.api.HobnobState;
import dev.hobnob.api.HobnobHosting;
import dev.hobnob.api.HobnobListeners;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobSettings;
import dev.hobnob.api.HobnobWay;
import org.jspecify.annotations.Nullable;
import sprouts.Association;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/// The one public class behind the interface [Hobnob]: apps get one from [#open], and need nothing else here.
public final class HobnobCore implements Hobnob {

    private static final Association<HobnobPeerId, HobnobConnection> NO_CONNECTIONS = Association.between(HobnobPeerId.class, HobnobConnection.class);
    private static final Duration TIME_TO_CLOSE = Duration.ofSeconds(15);

    private final HobnobSettings settings;
    private final Background background = new Background();
    private final Watchers watchers = new Watchers();
    private final Transports transports;
    private final Object closing = new Object();
    private final Object lock = new Object();
    // Everything below is guarded by the lock.
    private final Map<HobnobPeerId, Visit> visits = new HashMap<>(); // Also those that are just ending.
    private HobnobState state;
    private @Nullable Reception latestReception; // It may be closed, or closing.
    private boolean closed;

    private HobnobCore(HobnobSettings settings) {
        this.settings = settings;
        this.transports = Transports.of(settings, background);
        this.state = new HobnobState(settings.secret().peerId(), new HobnobHosting.Off(), NO_CONNECTIONS);
    }

    /// A new Hobnob, which does nothing until it is [told][Hobnob#tell] to. Opening one does not touch the network.
    ///
    /// It does not keep the program running: a host whose `main` returns ends, and has to wait for something if it should not.
    ///
    /// Only one Hobnob at a time can host with the same secret. With two, guests get to either of them.
    public static Hobnob open(HobnobSettings settings) { return new HobnobCore(settings); }

    @Override public HobnobState state() {
        synchronized (lock) {
            return state;
        }
    }

    @Override public Subscription watch(Runnable whenChanged) { return watchers.add(whenChanged); }

    @Override public void tell(HobnobCommand command) {
        synchronized (lock) {
            if (closed) return;
            switch (command) {
                case HobnobCommand.Connect(var host) -> connect(host);
                case HobnobCommand.Disconnect(var host) -> disconnect(host);
                case HobnobCommand.StartHosting(var listeners) -> startHosting(listeners);
                case HobnobCommand.StopHosting() -> stopHosting();
            }
        }
    }

    private void connect(HobnobPeerId host) {
        boolean isGoingOn = switch (state.connectionTo(host).orElse(null)) {
            case HobnobConnection.Connecting _, HobnobConnection.Connected _ -> true;
            case HobnobConnection.Unreachable _, HobnobConnection.Lost _ -> false;
            case null -> false;
        };
        if (isGoingOn) return;
        change(new HobnobState(state.self(), state.hosting(), state.connections().put(host, new HobnobConnection.Connecting(HobnobWay.FAST))));
        visits.put(host, new Visit(host, visits.get(host), transports, settings.protocol(), background, this::visitGoesOn, this::visitEnded));
    }

    private void visitGoesOn(Visit visit, HobnobConnection connection) {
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

    private void disconnect(HobnobPeerId host) {
        if (state.connectionTo(host).isEmpty()) return;
        change(new HobnobState(state.self(), state.hosting(), state.connections().remove(host)));
        Visit visit = visits.get(host);
        if (visit != null) visit.cancel();
    }

    private void startHosting(HobnobListeners listeners) {
        if (state.hosting() instanceof HobnobHosting.On on && on.listeners().equals(listeners)) return;
        var reception = new Reception(listeners, latestReception, this::wayInChanged);
        latestReception = reception;
        var preparing = new HobnobReadiness.Preparing();
        change(new HobnobState(state.self(), new HobnobHosting.On(listeners, preparing, preparing), state.connections()));
        background.start("reception", () -> reception.open(transports));
    }

    private void wayInChanged(Reception reception, UnaryOperator<HobnobHosting.On> change) {
        synchronized (lock) {
            // It may have ended, and even been followed by another one, in the meantime.
            if (latestReception != reception || !(state.hosting() instanceof HobnobHosting.On hosting)) return;
            HobnobHosting.On changed = change.apply(hosting);
            if (!changed.equals(hosting)) change(new HobnobState(state.self(), changed, state.connections()));
        }
    }

    private void stopHosting() {
        if (latestReception == null || state.hosting() instanceof HobnobHosting.Off) return;
        change(new HobnobState(state.self(), new HobnobHosting.Off(), state.connections()));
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
                change(new HobnobState(state.self(), new HobnobHosting.Off(), NO_CONNECTIONS));
            }
            if (reception != null) reception.close();
            background.awaitEnd(TIME_TO_CLOSE);
            transports.close();
        }
    }
}
