package dev.hobnob.core;

import computer.iroh.BiStream;
import computer.iroh.RecvStream;
import computer.iroh.SendStream;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Arrays;

/// One of Iroh's streams, with its two directions as Java's streams of bytes.
final class IrohStream implements DuplexStream {

    private final BiStream stream;
    private final RecvStream receiving;
    private final SendStream sending;

    IrohStream(BiStream stream) {
        this.stream = stream;
        this.receiving = stream.recv();
        this.sending = stream.send();
    }

    @Override public InputStream input() {
        return new InputStream() {
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] into, int offset, int length) throws IOException {
                if (length == 0) return 0;
                byte[] bytes = waitFor(() -> IrohCall.read(receiving, length));
                if (bytes.length == 0) return -1;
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
                waitFor(() -> {
                    IrohCall.await(continuation -> sending.writeAll(bytes, continuation));
                    return bytes;
                });
            }
        };
    }

    @Override public void finishOutput() throws IOException {
        waitFor(() -> {
            IrohCall.await(sending::finish);
            return sending;
        });
    }

    @Override public void close() {
        Closing.quietly(sending);
        Closing.quietly(receiving);
        Closing.quietly(stream);
    }

    private interface Calling<T> {
        T call() throws Exception;
    }

    private static <T> T waitFor(Calling<T> calling) throws IOException {
        try {
            return calling.call();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted");
        } catch (Exception failed) {
            throw new IOException(IrohCall.reason(failed), failed);
        }
    }
}
