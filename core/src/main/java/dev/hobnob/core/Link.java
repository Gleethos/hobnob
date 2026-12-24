package dev.hobnob.core;

import java.io.IOException;

/// A connection to a host that was reached, on which any number of streams can be opened.
interface Link extends AutoCloseable {

    /// Opens another stream to the host's listener.
    DuplexStream open() throws IOException, InterruptedException;

    /// Waits until the connection broke off or was closed. Not every way notices that a host is gone.
    void awaitEnd() throws InterruptedException;

    @Override void close();
}
