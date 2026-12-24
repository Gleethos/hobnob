package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// Stands between a way that brings guests as sockets and the app's listener, and lets those through
/// that begin with the [greeting][StreamGreeting].
final class GreetingGate implements AutoCloseable {

    private static final int WAITING_SOCKETS = 50;

    private final ServerSocket entry;
    private final ListenerBridge bridge;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();

    GreetingGate(InetSocketAddress listener, HobnobProtocol protocol, Background background) throws IOException {
        this.bridge = new ListenerBridge(listener, protocol, background);
        this.entry = new ServerSocket(0, WAITING_SOCKETS, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        background.start("greeting-gate", this::acceptGuests);
    }

    InetSocketAddress address() { return new InetSocketAddress(entry.getInetAddress(), entry.getLocalPort()); }

    private void acceptGuests() {
        while (!entry.isClosed()) {
            Socket guest;
            try {
                guest = entry.accept();
            } catch (IOException closed) {
                return;
            }
            open.add(guest);
            if (entry.isClosed()) Closing.quietly(guest);
            bridge.bring(DuplexStream.of(guest), entry.getInetAddress(), () -> {}, () -> open.remove(guest));
        }
    }

    @Override public void close() {
        Closing.quietly(entry);
        bridge.close();
        open.forEach(Closing::quietly);
    }
}
