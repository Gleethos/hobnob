package dev.hobnob.core;

import dev.hobnob.api.HobnobPeerSecret;
import dev.hobnob.api.HobnobProtocol;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobTrouble;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Consumer;

/// Lets guests in through Tor: a program that keeps an onion service, and is started again when it ends.
final class TorEntrance implements Transport.Entrance {

    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(10);
    private static final Duration TIME_TO_ANSWER = Duration.ofSeconds(2);
    /// How long it may take without the app being told that something is wrong.
    private static final Duration TIME_TO_CONNECT = Duration.ofSeconds(30);
    private static final Duration PAUSE_BETWEEN_CHECKS = Duration.ofSeconds(1);
    private static final Duration TIME_FOR_GOODBYE = Duration.ofSeconds(1);
    private static final Duration TIME_TO_TELL_RELAYS = Duration.ofMillis(300);
    private static final Duration TIME_TO_CLOSE = Duration.ofSeconds(10);

    private final HobnobPeerSecret secret;
    private final HobnobProtocol protocol;
    private final TorProgram program;
    private final InetSocketAddress listener;
    private final Background background;
    private final Consumer<HobnobReadiness> report;
    /// Only the keeper uses it.
    private Duration patienceWithProgram = TorProgram.Running.PATIENCE_WITHOUT_PROGRESS;
    private final Thread keeper;

    TorEntrance(HobnobPeerSecret secret, HobnobProtocol protocol, TorProgram program, InetSocketAddress listener,
                Background background, Consumer<HobnobReadiness> report) {
        this.secret = secret;
        this.protocol = protocol;
        this.program = program;
        this.listener = listener;
        this.background = background;
        this.report = report;
        this.keeper = background.start("tor-entrance", this::keepOpen);
    }

    private void keepOpen() {
        try {
            program.requireExecutable();
            while (true) {
                report.accept(new HobnobReadiness.TryingAgain(openUntilItFails()));
                Thread.sleep(PAUSE_AFTER_FAILURE);
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        } catch (TorProblem missing) {
            report.accept(new HobnobReadiness.Unavailable(missing.trouble()));
        }
    }

    private HobnobTrouble openUntilItFails() throws InterruptedException {
        try (TorProgram.Running tor = program.start(TorProgram.Task.HOST)) {
            return switch (protocol.traffic()) {
                // Tor brings the guests to the app's listener by itself.
                case HTTP -> serveUntilItEnds(tor, listener);
                // The greeting has to be taken out before.
                case BYTES -> {
                    try (var gate = new GreetingGate(listener, protocol, background)) {
                        yield serveUntilItEnds(tor, gate.address());
                    }
                }
            };
        } catch (TorProblem problem) {
            return problem.trouble();
        } catch (IOException | RuntimeException failed) {
            return new HobnobTrouble(HobnobTrouble.Kind.FAILED, "Tor could not be started: " + TorProblem.reason(failed));
        }
    }

    private HobnobTrouble serveUntilItEnds(TorProgram.Running tor, InetSocketAddress target) throws IOException, InterruptedException {
        tor.control().askForNews(TorDeadline.in(TIME_TO_ANSWER, "Tor control reply timed out"));
        byte[] key = keyForTor();
        try {
            OnionAddress address = tor.control().addOnion(key, target, TorDeadline.in(TIME_TO_ANSWER, "Tor control reply timed out"));
            if (!address.equals(OnionAddress.of(secret.peerId()))) throw TorProblem.failed("Tor reported a different onion service identity");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
        try {
            return reportUntilItEnds(tor);
        } finally {
            sayGoodbye(tor);
        }
    }

    private HobnobTrouble reportUntilItEnds(TorProgram.Running tor) throws IOException, InterruptedException {
        Duration patience = patienceWithProgram;
        background.start("tor-watch", () -> tor.endWhenStuck(patience));
        patienceWithProgram = TorProgram.Running.moreThan(patience);
        long deadline = System.nanoTime() + TIME_TO_CONNECT.toNanos();
        while (!tor.process().waitFor(PAUSE_BETWEEN_CHECKS)) {
            boolean isConnected = tor.control().isConnected(TorDeadline.in(TIME_TO_ANSWER, "Tor control reply timed out"));
            if (isConnected && tor.control().isAnnounced())
                report.accept(new HobnobReadiness.Ready());
            else if (System.nanoTime() - deadline > 0)
                report.accept(new HobnobReadiness.TryingAgain(new HobnobTrouble(HobnobTrouble.Kind.TIMED_OUT, "Tor is not connected to its network")));
        }
        return tor.whyItEnded().trouble();
    }

    /// This is done in any case, so an interruption is kept for later.
    private void sayGoodbye(TorProgram.Running tor) {
        boolean interrupted = Thread.interrupted();
        try {
            tor.control().removeOnion(OnionAddress.of(secret.peerId()), TorDeadline.in(TIME_FOR_GOODBYE, "Tor control reply timed out"));
            // The program says yes first and tells the relays then.
            Thread.sleep(TIME_TO_TELL_RELAYS);
        } catch (IOException ending) {
            // Then the relays notice by themselves, only later.
        } catch (InterruptedException closing) {
            interrupted = true;
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    /// Tor takes an Ed25519 key in the form it has after the first step of RFC 8032, section 5.1.5, in base64.
    private byte[] keyForTor() {
        byte[] seed = secret.bytes();
        byte[] expanded = new byte[0];
        try {
            expanded = MessageDigest.getInstance("SHA-512").digest(seed);
            expanded[0] &= (byte) 0b1111_1000;
            expanded[31] = (byte) ((expanded[31] & 0b0111_1111) | 0b0100_0000);
            return Base64.getEncoder().encode(expanded);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            Arrays.fill(seed, (byte) 0);
            Arrays.fill(expanded, (byte) 0);
        }
    }

    @Override public void close() {
        keeper.interrupt();
        Background.awaitEnd(keeper, TIME_TO_CLOSE);
    }
}
