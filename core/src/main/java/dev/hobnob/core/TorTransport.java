package dev.hobnob.core;

import dev.hobnob.api.HobnobPeerSecret;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobProtocol;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobTrouble;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/// The way through [Tor](https://www.torproject.org): hosts are onion services, which need no open port and no
/// address of their own, and are reached through several relays, none of which knows both sides. It gets
/// through many networks that block the fast way, at the price of time.
final class TorTransport implements Transport {

    private static final Duration TIME_TO_ANSWER = Duration.ofSeconds(2);

    private final HobnobPeerSecret secret;
    private final HobnobProtocol protocol;
    private final TorProgram program;
    private final Duration patience;
    private final Background background;
    private final ReentrantLock lock = new ReentrantLock();
    private @Nullable Connector connector; // Guarded by the lock.
    private Duration patienceWithProgram = TorProgram.Running.PATIENCE_WITHOUT_PROGRESS; // Guarded by the lock.
    private boolean closed; // Guarded by the lock.

    TorTransport(HobnobPeerSecret secret, HobnobProtocol protocol, TorProgram program, Duration patience, Background background) {
        this.secret = secret;
        this.protocol = protocol;
        this.program = program;
        this.patience = patience;
        this.background = background;
    }

    /// A program that runs to take connections to hosts. All of them share it.
    ///
    /// @param known the hosts that it has looked for already
    private record Connector(TorProgram.Running tor, TorDial dial, Set<OnionAddress> known) {

        /// Has the program look for a host that it knows afresh. By itself, it would go on for minutes to look where the host was before, and not
        /// find one that has started again since.
        void prepareFor(OnionAddress host) {
            if (!known.add(host)) lookAfresh();
        }

        void lookAfresh() {
            try {
                tor.control().forgetHosts(TorDeadline.in(TIME_TO_ANSWER, "Tor did not take a command in time"));
            } catch (IOException ending) {
                // The program does not take commands any more, so it is about to end, which others notice.
            } catch (InterruptedException givenUp) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override public boolean isAvailable() { return program.isThere(); }

    @Override public Link reach(HobnobPeerId host) throws CannotReach, InterruptedException {
        try {
            Connector running = runningConnector();
            var deadline = TorDeadline.in(patience, "Tor SOCKS dial timed out");
            while (true) {
                try {
                    running.prepareFor(OnionAddress.of(host));
                    var link = new TorLink(running, OnionAddress.of(host));
                    link.reachHost(deadline);
                    return link;
                } catch (OtherProtocol other) {
                    throw new CannotReach(HobnobTrouble.Kind.OTHER_PROTOCOL, TorProblem.reason(other));
                } catch (IOException failed) {
                    if (!running.tor.isStuck()) throw failed;
                }
                running = runningConnector();
            }
        } catch (TorProblem problem) {
            throw new CannotReach(problem.trouble().kind(), problem.trouble().details());
        } catch (IOException | RuntimeException failed) {
            throw new CannotReach(HobnobTrouble.Kind.FAILED, "Tor could not be started or used: " + TorProblem.reason(failed));
        }
    }

    /// Starts the program when it does not run yet, or not any more.
    private Connector runningConnector() throws IOException, InterruptedException {
        lock.lockInterruptibly();
        try {
            if (closed) throw TorProblem.failed("Tor client closed");
            if (connector != null && connector.tor.process().isAlive()) return connector;
            if (connector != null) connector.tor.close();
            connector = null;
            TorProgram.Running tor = program.start(TorProgram.Task.CONNECT);
            try {
                int socksPort = tor.control().socksPort(TorDeadline.in(TIME_TO_ANSWER, "Tor startup timed out"));
                connector = new Connector(tor, new TorDial(tor, socksPort, background), ConcurrentHashMap.newKeySet());
                Duration patienceWithThisOne = patienceWithProgram;
                background.start("tor-watch", () -> tor.endWhenStuck(patienceWithThisOne));
                patienceWithProgram = TorProgram.Running.moreThan(patienceWithProgram);
                return connector;
            } catch (IOException | InterruptedException failed) {
                tor.close();
                throw failed;
            }
        } finally {
            lock.unlock();
        }
    }

    @Override public Entrance letGuestsIn(InetSocketAddress listener, Consumer<HobnobReadiness> report) {
        return new TorEntrance(secret, protocol, program, listener, background, report);
    }

    @Override public void close() {
        lock.lock();
        try {
            closed = true;
            if (connector != null) connector.tor.close();
            connector = null;
        } finally {
            lock.unlock();
        }
    }

    private final class TorLink implements Link {

        /// A host's web server may close a socket on which nothing comes for a while.
        private static final Duration KEEPS = Duration.ofSeconds(10);

        private final Connector connector;
        private final OnionAddress host;
        private @Nullable Unused unused; // Guarded by this.
        private final CompletableFuture<Void> hostIsGone = new CompletableFuture<>();
        private final AtomicBoolean isLooking = new AtomicBoolean();
        private volatile int route = TorSocks.USUAL_ROUTE;
        private volatile boolean closed;

        /// The stream that showed that the host is there, until the app needs one.
        private record Unused(Socket socket, DuplexStream stream, long sinceNanos) {

            boolean isGoodFor(HobnobProtocol protocol) {
                return System.nanoTime() - sinceNanos < KEEPS.toNanos() && switch (protocol.traffic()) {
                    // The host's app may have said something already.
                    case BYTES -> true;
                    case HTTP -> isSilent();
                };
            }

            /// A web server says nothing before it is asked. When something can be read, this is the end.
            private boolean isSilent() {
                try {
                    socket.setSoTimeout(1);
                    socket.getInputStream().read();
                    return false;
                } catch (SocketTimeoutException silent) {
                    return true;
                } catch (IOException broken) {
                    return false;
                } finally {
                    try {
                        socket.setSoTimeout(0);
                    } catch (IOException broken) {
                        // Whoever uses it finds out.
                    }
                }
            }
        }

        TorLink(Connector connector, OnionAddress host) {
            this.connector = connector;
            this.host = host;
        }

        synchronized void reachHost(TorDeadline deadline) throws IOException, InterruptedException {
            Socket socket = connect(deadline);
            try {
                DuplexStream stream = StreamGreeting.begin(protocol, DuplexStream.of(socket));
                socket.setSoTimeout(deadline.millisLeft());
                // This reads the host's answer to the greeting, if the protocol has one.
                stream.input();
                socket.setSoTimeout(0);
                unused = new Unused(socket, stream, System.nanoTime());
            } catch (SocketTimeoutException late) {
                socket.close();
                throw TorProblem.timedOut("the host did not answer the greeting in time");
            } catch (IOException broken) {
                socket.close();
                // An interruption closes a socket from which a virtual thread is reading.
                if (Thread.interrupted()) throw new InterruptedException();
                throw broken;
            }
        }

        @Override public DuplexStream open() throws IOException, InterruptedException {
            Unused first = takeUnused();
            if (first != null && first.isGoodFor(protocol)) return watched(first.stream);
            if (first != null) first.stream.close();
            return watched(StreamGreeting.begin(protocol, DuplexStream.of(connectAgain())));
        }

        /// The host was there before. When there is no way to it any more, the connection is lost.
        private Socket connectAgain() throws IOException, InterruptedException {
            try {
                return connect(TorDeadline.in(patience, "Tor SOCKS dial timed out"));
            } catch (IOException gone) {
                hostIsGone.complete(null);
                throw gone;
            }
        }

        /// A stream was cut off. That may have been the host's app, or the host is gone, which Tor does not tell.
        private void lookForHost() {
            if (closed || !isLooking.compareAndSet(false, true)) return;
            background.start("tor-look", () -> {
                try {
                    Closing.quietly(connectAgain());
                } catch (IOException gone) {
                    // The connection is lost now.
                } catch (InterruptedException closing) {
                    Thread.currentThread().interrupt();
                } finally {
                    isLooking.set(false);
                }
            });
        }

        private DuplexStream watched(DuplexStream stream) { return new WatchedStream(stream, protocol, this::lookForHost); }

        private synchronized @Nullable Unused takeUnused() {
            Unused taken = unused;
            unused = null;
            return taken;
        }

        private Socket connect(TorDeadline deadline) throws IOException, InterruptedException {
            if (closed) throw new IOException("the connection was closed");
            connector.tor.requireAlive();
            TorDial.Arrival arrival = connector.dial.reach(host, route, connector::lookAfresh, deadline);
            route = arrival.route();
            return arrival.socket();
        }

        /// Tor does not tell whether the host is still there. So this ends with the program, or when somebody needed the host and did not find it.
        @Override public void awaitEnd() throws InterruptedException {
            try {
                CompletableFuture.anyOf(connector.tor.process().onExit(), hostIsGone).get();
            } catch (ExecutionException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        @Override public void close() {
            closed = true;
            Unused first = takeUnused();
            if (first != null) first.stream.close();
        }
    }
}
