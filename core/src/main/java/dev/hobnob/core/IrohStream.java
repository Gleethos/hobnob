package dev.hobnob.core;

import computer.iroh.BiStream;
import computer.iroh.RecvStream;
import computer.iroh.SendStream;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// One of Iroh's streams, with its two directions as Java's streams of bytes.
final class IrohStream implements DuplexStream {

    private final BiStream stream;
    private final RecvStream receiving;
    private final SendStream sending;
    private final Runnable whenUsed;
    private final Set<IrohCall<?>> goingOn = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    /// @param whenUsed runs each time that something came through it, in either direction
    IrohStream(BiStream stream, Runnable whenUsed) {
        this.stream = stream;
        this.receiving = stream.recv();
        this.sending = stream.send();
        this.whenUsed = whenUsed;
    }

    @Override public InputStream input() {
        return new InputStream() {
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] into, int offset, int length) throws IOException {
                if (length == 0) return 0;
                byte @Nullable [] bytes = waitFor(() -> IrohCall.read(receiving, length));
                if (bytes == null || bytes.length == 0) return -1;
                whenUsed.run();
                System.arraycopy(bytes, 0, into, offset, bytes.length);
                return bytes.length;
            }
        };
    }

    @Override public OutputStream output() {
        return new OutputStream() {
            @Override public void write(int one) throws IOException { write(new byte[]{(byte) one}, 0, 1); }

            @Override public void write(byte[] from, int offset, int length) throws IOException {
                if (length == 0) return;
                byte[] bytes = Arrays.copyOfRange(from, offset, offset + length);
                waitFor(() -> IrohCall.start(continuation -> sending.writeAll(bytes, continuation)));
                whenUsed.run();
            }
        };
    }

    @Override public void finishOutput() throws IOException { waitFor(() -> IrohCall.start(sending::finish)); }

    @Override public void whenAbandoned(Runnable leaving) {
        try {
            IrohCall<Object> call = IrohCall.stopped(sending);
            goingOn.add(call);
            call.whenThere(code -> {
                goingOn.remove(call);
                // Without a code, everything has arrived.
                if (code != null && !closed) leaving.run();
            });
            if (closed) call.abandon();
        } catch (Exception over) {
            // Then the next read or write finds out.
        }
    }

    /// Also ends every read and write that is still going on, with an exception.
    @Override public void close() {
        closed = true;
        goingOn.forEach(IrohCall::abandon);
        Closing.quietly(sending);
        Closing.quietly(receiving);
        Closing.quietly(stream);
    }

    private interface Starting<T> {
        IrohCall<T> start() throws Exception;
    }

    private <T> @Nullable T waitFor(Starting<T> starting) throws IOException {
        try {
            IrohCall<T> call = starting.start();
            goingOn.add(call);
            try {
                if (closed) call.abandon();
                return call.await();
            } catch (InterruptedException givenUp) {
                call.abandon();
                throw givenUp;
            } finally {
                goingOn.remove(call);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted");
        } catch (Exception failed) {
            throw new IOException(IrohCall.reason(failed), failed);
        }
    }
}
