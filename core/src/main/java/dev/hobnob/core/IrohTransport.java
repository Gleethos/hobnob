package dev.hobnob.core;

import computer.iroh.BiStream;
import computer.iroh.Connection;
import computer.iroh.Endpoint;
import computer.iroh.EndpointAddr;
import computer.iroh.EndpointId;
import dev.hobnob.api.HobnobPeerSecret;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobTrouble;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/// The way through [Iroh](https://iroh.computer): connections of QUIC, straight from device to device when the
/// networks allow it, and through a relay that cannot read them otherwise.
final class IrohTransport implements Transport {

    /// How Iroh writes the TLS alert `no_application_protocol` (RFC 7301). It has no other way to tell.
    private static final String NO_COMMON_PROTOCOL = "error 120:";

    private final HobnobPeerSecret secret;
    private final IrohEndpoints endpoints;
    private final IrohWorld world;
    private final Duration patience;
    private final GuestAddresses guestAddresses;
    private final Background background;

    IrohTransport(HobnobPeerSecret secret, IrohEndpoints endpoints, Duration patience, GuestAddresses guestAddresses, Background background) {
        this.secret = secret;
        this.endpoints = endpoints;
        this.world = endpoints.world();
        this.patience = patience;
        this.guestAddresses = guestAddresses;
        this.background = background;
    }

    @Override public Link reach(HobnobPeerId host) throws CannotReach, InterruptedException {
        try {
            Endpoint endpoint = endpoints.open(secretFor(host), patience);
            Connection connection = null;
            try {
                connection = connect(endpoint, host);
                return new IrohLink(endpoint, connection);
            } finally {
                // Saying goodbye takes a second when there was nobody, and the slow way need not wait for it.
                if (connection == null) background.start("iroh-shutdown", () -> IrohEndpoints.close(endpoint));
            }
        } catch (TimeoutException late) {
            throw new CannotReach(HobnobTrouble.Kind.TIMED_OUT, "Iroh dial timed out");
        } catch (CannotReach | InterruptedException known) {
            throw known;
        } catch (LinkageError missing) {
            throw new CannotReach(HobnobTrouble.Kind.UNAVAILABLE, "Iroh unavailable: " + IrohCall.reason(missing));
        } catch (Exception failed) {
            String reason = IrohCall.reason(failed);
            var kind = reason.contains(NO_COMMON_PROTOCOL) ? HobnobTrouble.Kind.OTHER_PROTOCOL : HobnobTrouble.Kind.FAILED;
            throw new CannotReach(kind, "Iroh dial failed: " + reason);
        }
    }

    private Connection connect(Endpoint endpoint, HobnobPeerId host) throws Exception {
        try (var id = EndpointId.Companion.fromBytes(host.publicKey());
             var address = new EndpointAddr(id, null, world.addressesOf(host))) {
            var connection = Objects.requireNonNull(IrohCall.<Connection>await(
                    continuation -> endpoint.connect(address, endpoints.protocolName(), continuation), patience));
            try (var reached = connection.remoteId()) {
                if (reached.equals(id)) return connection;
            }
            Closing.quietly(connection);
            throw new IOException("it led to another peer");
        }
    }

    /// The key that this peer shows to `host`: made from its secret and the host, so that the host
    /// recognizes a guest that comes again, but two hosts cannot tell that they have the same guest.
    private byte[] secretFor(HobnobPeerId host) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(secret.bytes());
            return digest.digest(host.publicKey());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public Entrance letGuestsIn(InetSocketAddress listener, Consumer<HobnobReadiness> report) {
        return new IrohEntrance(secret, endpoints, listener, guestAddresses, background, report);
    }

    private final class IrohLink implements Link {

        private final Endpoint endpoint;
        private final Connection connection;

        IrohLink(Endpoint endpoint, Connection connection) {
            this.endpoint = endpoint;
            this.connection = connection;
        }

        @Override public DuplexStream open() throws IOException, InterruptedException {
            try {
                BiStream stream = IrohCall.await(connection::openBi, patience);
                return StreamGreeting.begin(endpoints.protocol(), new IrohStream(Objects.requireNonNull(stream), () -> {}));
            } catch (InterruptedException closing) {
                throw closing;
            } catch (Exception failed) {
                throw new IOException("no stream to the host: " + IrohCall.reason(failed), failed);
            }
        }

        @Override public void awaitEnd() throws InterruptedException {
            try {
                @Nullable String _ = IrohCall.<String>await(connection::closed);
            } catch (InterruptedException closing) {
                throw closing;
            } catch (Exception ended) {
                // It ended in some way.
            }
        }

        @Override public void close() {
            Closing.quietly(connection);
            IrohEndpoints.close(endpoint);
        }
    }
}
