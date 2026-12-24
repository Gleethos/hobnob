package dev.hobnob.core;

import computer.iroh.Endpoint;
import computer.iroh.EndpointBuilder;
import computer.iroh.IrohException;
import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobTrouble;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/// Where Iroh's endpoints find each other.
sealed interface IrohWorld {

    /// Sets up the endpoint that `builder` makes for this world.
    void prepare(EndpointBuilder builder) throws IrohException;

    /// Where `host` is known to be. None means that Iroh finds out by itself.
    List<String> addressesOf(HobnobPeerId host) throws CannotReach;

    /// Lets others find the endpoint of `host`, which listens at `addresses`, until the result is closed.
    AutoCloseable announce(HobnobPeerId host, List<String> addresses) throws IOException;

    /// Returns once others can find `endpoint`, which was [announced][#announce] before. That is at once when they already can.
    ///
    /// @throws TimeoutException if they still cannot after `atMost`
    void awaitFindable(Endpoint endpoint, Duration atMost) throws Exception;

    /// Iroh's public servers help the endpoints to find each other, and pass on what they send, encrypted,
    /// when they cannot reach each other directly.
    record Internet() implements IrohWorld {
        @Override public void prepare(EndpointBuilder builder) { builder.applyN0(); }
        @Override public List<String> addressesOf(HobnobPeerId host) { return List.of(); }
        @Override public AutoCloseable announce(HobnobPeerId host, List<String> addresses) { return () -> {}; }

        /// An endpoint that has reached one of the servers tells them where it is, and others ask them.
        @Override public void awaitFindable(Endpoint endpoint, Duration atMost) throws Exception { IrohCall.await(endpoint::online, atMost); }
    }

    /// The endpoints listen on this device alone, and leave a note where the others look.
    record ThisDevice(NoticeBoard board) implements IrohWorld {
        @Override public void prepare(EndpointBuilder builder) throws IrohException { bindToThisDevice(builder); }

        @Override public List<String> addressesOf(HobnobPeerId host) throws CannotReach {
            List<String> addresses = board.read(host);
            if (addresses.isEmpty()) throw new CannotReach(HobnobTrouble.Kind.FAILED, "no note about this peer on the notice board");
            return addresses;
        }

        @Override public AutoCloseable announce(HobnobPeerId host, List<String> addresses) throws IOException {
            return board.put(host, addresses);
        }

        @Override public void awaitFindable(Endpoint endpoint, Duration atMost) {}
    }

    /// Whatever is sent gets lost, as behind a firewall, and nobody finds an endpoint.
    record Blocked() implements IrohWorld {
        // The port for "discard", which answers nothing.
        private static final String NOWHERE = "127.0.0.1:9";

        @Override public void prepare(EndpointBuilder builder) throws IrohException { bindToThisDevice(builder); }
        @Override public List<String> addressesOf(HobnobPeerId host) { return List.of(NOWHERE); }
        @Override public AutoCloseable announce(HobnobPeerId host, List<String> addresses) { return () -> {}; }

        @Override public void awaitFindable(Endpoint endpoint, Duration atMost) throws Exception {
            Thread.sleep(atMost);
            throw new TimeoutException();
        }
    }

    private static void bindToThisDevice(EndpointBuilder builder) throws IrohException {
        builder.applyMinimal();
        builder.bindAddr("127.0.0.1:0");
        builder.bindAddr("[::1]:0");
    }
}
