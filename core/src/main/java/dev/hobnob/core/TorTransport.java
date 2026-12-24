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
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/// The way through [Tor](https://www.torproject.org): hosts are onion services, which need no open port and no
/// address of their own, and are reached through several relays, none of which knows both sides. It gets
/// through many networks that block the fast way, at the price of time.
final class TorTransport implements Transport {

    private final HobnobPeerSecret secret;
    private final HobnobProtocol protocol;
    private final TorProgram program;
    private final Duration patience;
    private final Background background;
    private final ReentrantLock lock = new ReentrantLock();
    private @Nullable Connector connector; // Guarded by the lock.
    private boolean closed; // Guarded by the lock.

    TorTransport(HobnobPeerSecret secret, HobnobProtocol protocol, TorProgram program, Duration patience, Background background) {
        this.secret = secret;
        this.protocol = protocol;
        this.program = program;
        this.patience = patience;
        this.background = background;
    }

    /// A program that runs to take connections to hosts, at `socksPort`. All of them share it.
    private record Connector(TorProgram.Running tor, int socksPort) {}

    @Override public Link reach(HobnobPeerId host) throws CannotReach, InterruptedException {
        try {
            var link = new TorLink(runningConnector(), OnionAddress.of(host));
            link.reachHost();
            return link;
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
                connector = new Connector(tor, tor.control().socksPort(TorDeadline.in(Duration.ofSeconds(2), "Tor startup timed out")));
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
        private volatile boolean closed;

        /// The stream that showed that the host is there, until the app needs one.
        private record Unused(DuplexStream stream, long sinceNanos) {}

        TorLink(Connector connector, OnionAddress host) {
            this.connector = connector;
            this.host = host;
        }

        synchronized void reachHost() throws IOException, InterruptedException {
            var deadline = TorDeadline.in(patience, "Tor SOCKS dial timed out");
            Socket socket = connect(deadline);
            try {
                DuplexStream stream = StreamGreeting.begin(protocol, DuplexStream.of(socket));
                socket.setSoTimeout(deadline.millisLeft());
                // This reads the host's answer to the greeting, if the protocol has one.
                stream.input();
                socket.setSoTimeout(0);
                unused = new Unused(stream, System.nanoTime());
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
            if (first != null && System.nanoTime() - first.sinceNanos < KEEPS.toNanos()) return first.stream;
            if (first != null) first.stream.close();
            return StreamGreeting.begin(protocol, DuplexStream.of(connect(TorDeadline.in(patience, "Tor SOCKS dial timed out"))));
        }

        private synchronized @Nullable Unused takeUnused() {
            Unused taken = unused;
            unused = null;
            return taken;
        }

        private Socket connect(TorDeadline deadline) throws IOException, InterruptedException {
            if (closed) throw new IOException("the connection was closed");
            connector.tor.requireAlive();
            return TorSocks.connect(connector.socksPort, host, deadline);
        }

        /// Tor does not tell whether the host is still there, only when the program itself ends.
        @Override public void awaitEnd() throws InterruptedException { connector.tor.process().waitFor(); }

        @Override public void close() {
            closed = true;
            Unused first = takeUnused();
            if (first != null) first.stream.close();
        }
    }
}
