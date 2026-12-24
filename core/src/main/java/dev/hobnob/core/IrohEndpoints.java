package dev.hobnob.core;

import computer.iroh.Endpoint;
import computer.iroh.EndpointBuilder;
import dev.hobnob.api.HobnobProtocol;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/// Making and ending Iroh's endpoints, which are what a device is for Iroh.
///
/// @param world    where they find each other
/// @param protocol what is spoken on them. Iroh turns away whoever wants to speak something else
record IrohEndpoints(IrohWorld world, HobnobProtocol protocol) {

    private static final Duration TIME_TO_SHUT_DOWN = Duration.ofSeconds(1);

    /// @param secret the Ed25519 private key that makes the endpoint who it is
    Endpoint open(byte[] secret, Duration atMost) throws Exception {
        try (var builder = new EndpointBuilder()) {
            world.prepare(builder);
            builder.alpns(List.of(protocolName()));
            builder.secretKey(secret);
            return Objects.requireNonNull(IrohCall.await(builder::bind, atMost));
        }
    }

    byte[] protocolName() { return protocol.name().getBytes(StandardCharsets.US_ASCII); }

    /// Ends the endpoint and all its connections, and tells the other sides. This takes up to a second.
    static void close(Endpoint endpoint) {
        boolean interrupted = Thread.interrupted();
        try {
            IrohCall.await(endpoint::shutdown, TIME_TO_SHUT_DOWN);
        } catch (InterruptedException hurry) {
            interrupted = true;
        } catch (Exception offline) {
            // It is released below, also when nobody could be told.
        } finally {
            Closing.quietly(endpoint);
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
