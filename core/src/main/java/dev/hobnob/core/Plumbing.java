package dev.hobnob.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;

/// Joins a local socket and a stream to another device, so that what goes into one comes out of the other.
final class Plumbing {

    private Plumbing() {}

    interface Copying {
        void copy(InputStream from, OutputStream to) throws IOException;
    }

    /// Copies in both directions until both ended, and keeps each end where it is: when one side says that
    /// it sends no more, the other hears that, and can still answer.
    ///
    /// When `remote` breaks, this throws, and the caller has to close `local`. When `local` breaks, the other side hears
    /// of that too, as nobody says anything any more that would tell it.
    ///
    /// @param sending how to copy what the local side sends
    static void join(Socket local, DuplexStream remote, Copying sending, Background background) throws IOException, InterruptedException {
        var isLocalSideGone = new AtomicBoolean();
        Thread sender = background.start("sender", () -> {
            try {
                sending.copy(local.getInputStream(), tellingWhenNotTaken(remote.output()));
                // The system tells only one of the two directions of a socket that it was cut off. The other one just ends.
                if (isLocalSideGone.get()) throw new EOFException("the local side was cut off");
                handOver(remote::finishOutput);
            } catch (NotTaken refused) {
                // The other side may still be answering, such as a web server that refuses a file that is too
                // large. So only this direction ends.
                stopReading(local);
            } catch (IOException broken) {
                // The local side was cut off, or sent something that cannot be passed on.
                Closing.quietly(local);
                remote.close();
            }
        });
        try {
            remote.input().transferTo(tellingWhenNotTaken(local.getOutputStream()));
            local.shutdownOutput();
        } catch (NotTaken gone) {
            // What the local side said before it left, such as why it refuses that file, may still be on its way.
            isLocalSideGone.set(true);
            sender.join();
            remote.close();
            throw gone;
        } catch (IOException broken) {
            remote.close();
            throw broken;
        }
        sender.join();
    }

    /// Whoever the bytes are for takes no more of them.
    private static final class NotTaken extends IOException {
        NotTaken(IOException cause) { super(cause); }
    }

    private interface Handing {
        void run() throws IOException;
    }

    private static void handOver(Handing handing) throws NotTaken {
        try {
            handing.run();
        } catch (IOException failed) {
            throw new NotTaken(failed);
        }
    }

    private static OutputStream tellingWhenNotTaken(OutputStream output) {
        return new OutputStream() {
            @Override public void write(int one) throws IOException { handOver(() -> output.write(one)); }
            @Override public void write(byte[] from, int offset, int length) throws IOException { handOver(() -> output.write(from, offset, length)); }
        };
    }

    private static void stopReading(Socket local) {
        try {
            local.shutdownInput();
        } catch (IOException alreadyClosed) {
            Closing.quietly(local);
        }
    }
}
