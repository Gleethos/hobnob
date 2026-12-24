package dev.hobnob.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/// Joins a local socket and a stream to another device, so that what goes into one comes out of the other.
final class Plumbing {

    private Plumbing() {}

    interface Copying {
        void copy(InputStream from, OutputStream to) throws IOException;
    }

    /// Copies in both directions until both ended, and keeps each end where it is: when one side says that
    /// it sends no more, the other hears that, and can still answer.
    ///
    /// When `remote` breaks, this throws, and the caller has to close `local`.
    ///
    /// @param sending how to copy what the local side sends
    static void join(Socket local, DuplexStream remote, Copying sending, Background background) throws IOException, InterruptedException {
        Thread sender = background.start("sender", () -> {
            try {
                sending.copy(local.getInputStream(), remote.output());
                remote.finishOutput();
            } catch (IOException broken) {
                // The other side may take no more, and still be answering, such as a web server that
                // refuses a file that is too large. So only this direction ends.
                stopReading(local);
            }
        });
        try {
            remote.input().transferTo(local.getOutputStream());
            local.shutdownOutput();
        } catch (IOException broken) {
            remote.close();
            throw broken;
        }
        sender.join();
    }

    private static void stopReading(Socket local) {
        try {
            local.shutdownInput();
        } catch (IOException alreadyClosed) {
            Closing.quietly(local);
        }
    }
}
