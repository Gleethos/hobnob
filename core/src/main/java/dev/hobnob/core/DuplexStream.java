package dev.hobnob.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/// Bytes in both directions, each of which ends by itself, like the two halves of a socket.
interface DuplexStream extends Closeable {

    InputStream input() throws IOException;

    OutputStream output() throws IOException;

    /// Tells the other side that no more bytes follow. It may still send some.
    void finishOutput() throws IOException;

    /// Runs `leaving` when the other side has closed its end without waiting for the rest of what this side sends. Not every
    /// way tells that.
    default void whenAbandoned(Runnable leaving) {}

    @Override void close();

    static DuplexStream of(Socket socket) {
        return new DuplexStream() {
            @Override public InputStream input() throws IOException { return socket.getInputStream(); }
            @Override public OutputStream output() throws IOException { return socket.getOutputStream(); }
            @Override public void finishOutput() throws IOException { socket.shutdownOutput(); }
            @Override public void close() { Closing.quietly(socket); }
        };
    }
}
