package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.Socket;

/// Closing things when nothing can be done about it if that fails.
final class Closing {

    private Closing() {}

    /// Closes `socket` of the app before the other side has finished. HTTP says by itself where an answer ends. With
    /// other protocols the app could take what it got for everything, so it sees an error and not a normal end.
    static void cutOff(Socket socket, HobnobProtocol protocol) {
        if (protocol.traffic() == HobnobProtocol.Traffic.BYTES) {
            try {
                socket.setSoLinger(true, 0);
            } catch (IOException alreadyClosed) {
                // Then the app has seen the end.
            }
        }
        quietly(socket);
    }

    static void quietly(@Nullable AutoCloseable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (Exception ignored) {
            // It is given up either way.
        }
    }
}
