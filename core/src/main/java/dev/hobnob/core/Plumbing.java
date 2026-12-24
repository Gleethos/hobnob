package dev.hobnob.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/// Joins a local socket and a stream to another device, so that what goes into one comes out of the other.
final class Plumbing {

    /// Enough for a thread to find out that its write has failed. Whoever only reads slowly may keep a write waiting for
    /// longer, and that is no failure.
    private static final Duration TIME_TO_NOTICE = Duration.ofMillis(500);

    private Plumbing() {}

    interface Copying {
        void copy(InputStream from, OutputStream to) throws IOException, InterruptedException;
    }

    /// Hears how far what the other device sends has got.
    interface Listening {
        Listening NOT = new Listening() {
            @Override public void somePassedOn() {}
            @Override public void allPassedOn() {}
        };

        /// The local side took some more of it.
        void somePassedOn();

        /// The local side has all of it, and knows that it was all.
        void allPassedOn();
    }

    static void join(Socket local, DuplexStream remote, Copying sending, Background background) throws IOException, InterruptedException {
        join(local, remote, sending, Listening.NOT, background);
    }

    /// Copies in both directions until both ended, and keeps each end where it is: when one side says that
    /// it sends no more, the other hears that, and can still answer.
    ///
    /// When `remote` breaks, this throws, and the caller has to close `local`. When `local` breaks, the other side hears
    /// of that too, as nobody says anything any more that would tell it.
    ///
    /// @param sending how to copy what the local side sends
    static void join(Socket local, DuplexStream remote, Copying sending, Listening listening, Background background) throws IOException, InterruptedException {
        var toLocal = new LocalOutput(local, listening);
        Thread sender = background.start("sender", () -> {
            try {
                sending.copy(local.getInputStream(), tellingWhenNotTaken(remote.output()));
                // The system tells only one of the two directions of a socket that it was cut off. The other one just ends.
                if (toLocal.isGone()) throw new EOFException("the local side was cut off");
                handOver(remote::finishOutput);
            } catch (NotTaken refused) {
                // The other side may still be answering, such as a web server that refuses a file that is too
                // large. So only this direction ends.
                stopReading(local);
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            } catch (IOException broken) {
                // The local side was cut off, or sent something that cannot be passed on.
                Closing.quietly(local);
                remote.close();
            }
        });
        try {
            remote.input().transferTo(toLocal);
            local.shutdownOutput();
            listening.allPassedOn();
        } catch (NotTaken gone) {
            // What the local side said before it left, such as why it refuses that file, may still be on its way.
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

    /// What the other device sends, on its way to the local side.
    private static final class LocalOutput extends OutputStream {

        private final Socket local;
        private final ReentrantLock writing = new ReentrantLock();
        private volatile boolean isGone = false;

        private final Listening listening;

        LocalOutput(Socket local, Listening listening) {
            this.local = local;
            this.listening = listening;
        }

        @Override public void write(int one) throws IOException { write(new byte[]{(byte) one}, 0, 1); }

        @Override public void write(byte[] from, int offset, int length) throws IOException {
            writing.lock();
            try {
                local.getOutputStream().write(from, offset, length);
                listening.somePassedOn();
            } catch (IOException failed) {
                isGone = true;
                throw new NotTaken(failed);
            } finally {
                writing.unlock();
            }
        }

        /// Whether a write has failed. When one is going on, this waits for a moment, as it may be about to fail.
        boolean isGone() throws InterruptedException {
            if (writing.tryLock(TIME_TO_NOTICE.toMillis(), TimeUnit.MILLISECONDS)) writing.unlock();
            return isGone;
        }
    }

    private static void stopReading(Socket local) {
        try {
            local.shutdownInput();
        } catch (IOException alreadyClosed) {
            Closing.quietly(local);
        }
    }
}
