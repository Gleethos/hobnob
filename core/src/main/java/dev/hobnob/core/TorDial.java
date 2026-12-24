package dev.hobnob.core;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/// Gets to hosts through one running Tor program, on more than one route when it has to.
///
/// A route leads through relays that Tor picks at random. Once in a while one of them does not answer, and Tor waits for it for the better part of a
/// minute. When it is asked again it goes on waiting on the same route. But it makes a new one for whoever logs in under another
/// name, as nobody should be able to see that the two belong together. So when the first route takes long, others are tried next to
/// it, and the first one that arrives is taken.
///
/// It can also be that Tor knows an outdated place of the host, as a host is at another one each time that it starts. So Tor has to look again,
/// after 10 seconds, 30, 70 and so on. Each time costs it what it has begun, and in a slow network it has to get further than the time before.
final class TorDial {

    private static final Duration HEAD_START = Duration.ofSeconds(10);
    private static final Duration PAUSE_BETWEEN_CHECKS = Duration.ofSeconds(1);

    private final TorProgram.Running tor;
    private final int socksPort;
    private final Background background;
    private final AtomicInteger latestRoute = new AtomicInteger(TorSocks.USUAL_ROUTE);

    TorDial(TorProgram.Running tor, int socksPort, Background background) {
        this.tor = tor;
        this.socksPort = socksPort;
        this.background = background;
    }

    /// @param route the one that led there, which is a good one to begin with the next time
    record Arrival(Socket socket, int route) {}

    /// @param route      the one to begin with
    /// @param lookAfresh has Tor forget where the host was
    Arrival reach(OnionAddress host, int route, Runnable lookAfresh, TorDeadline deadline) throws IOException, InterruptedException {
        var first = new CompletableFuture<Arrival>();
        var underWay = new AtomicInteger();
        var attempts = new ArrayList<Thread>();
        try {
            for (int next = route; ; next = latestRoute.incrementAndGet()) {
                int tried = next;
                underWay.incrementAndGet();
                attempts.add(background.start("tor-dial", () -> {
                    try {
                        var arrival = new Arrival(TorSocks.connect(socksPort, host, tried, deadline), tried);
                        if (!first.complete(arrival)) Closing.quietly(arrival.socket);
                    } catch (InterruptedException anotherWasFirst) {
                        Thread.currentThread().interrupt();
                    } catch (IOException | RuntimeException failed) {
                        if (underWay.decrementAndGet() == 0) first.completeExceptionally(failed);
                    }
                }));
                long since = System.nanoTime();
                // As long as Tor itself is not connected, it is nobody's fault.
                while (System.nanoTime() - since < HEAD_START.toNanos() || !tor.isConnectedFor(HEAD_START)) {
                    try {
                        return first.get(PAUSE_BETWEEN_CHECKS.toMillis(), TimeUnit.MILLISECONDS);
                    } catch (TimeoutException late) {
                        // The deadline ends all routes.
                    }
                }
                if (Integer.bitCount(attempts.size() + 1) == 1) lookAfresh.run();
            }
        } catch (ExecutionException allFailed) {
            throw allFailed.getCause() instanceof IOException cause ? cause : new IOException(allFailed.getCause());
        } catch (InterruptedException givenUp) {
            var _ = first.whenComplete((arrival, _) -> {
                if (arrival != null) Closing.quietly(arrival.socket);
            });
            first.cancel(false);
            throw givenUp;
        } finally {
            attempts.forEach(Thread::interrupt);
        }
    }
}
