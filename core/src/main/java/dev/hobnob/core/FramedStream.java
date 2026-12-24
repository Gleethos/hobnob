package dev.hobnob.core;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/// A stream that says by itself where each direction ends. All streams of a protocol that is
/// [any bytes][dev.hobnob.api.HobnobProtocol.Traffic#BYTES] are sent this way, after the [greeting][StreamGreeting].
///
/// Tor cannot end one direction alone: when one side has finished, the other cannot answer any more. And no way tells
/// for sure whether the other side has finished or was cut off. So the bytes are sent in frames: two bytes with the
/// length, the higher one first, and then as many bytes. A length of zero is the end of this direction.
final class FramedStream implements DuplexStream {

    private static final int MOST_BYTES_IN_FRAME = 0xffff;

    private final DuplexStream stream;

    FramedStream(DuplexStream stream) { this.stream = stream; }

    @Override public InputStream input() throws IOException {
        var frames = new DataInputStream(stream.input());
        return new InputStream() {
            private int leftInFrame = 0;
            private boolean isAtEnd = false;

            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] into, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (leftInFrame == 0 && !isAtEnd) {
                    leftInFrame = frames.readUnsignedShort();
                    isAtEnd = leftInFrame == 0;
                }
                if (isAtEnd) return -1;
                int read = frames.read(into, offset, Math.min(length, leftInFrame));
                if (read < 0) throw new EOFException("the stream was cut off");
                leftInFrame -= read;
                return read;
            }
        };
    }

    @Override public OutputStream output() throws IOException {
        OutputStream output = stream.output();
        return new OutputStream() {
            @Override public void write(int one) throws IOException { write(new byte[]{(byte) one}, 0, 1); }

            @Override public void write(byte[] from, int offset, int length) throws IOException {
                for (int done = 0; done < length; ) {
                    int size = Math.min(length - done, MOST_BYTES_IN_FRAME);
                    byte[] frame = new byte[2 + size];
                    frame[0] = (byte) (size >>> 8);
                    frame[1] = (byte) size;
                    System.arraycopy(from, offset + done, frame, 2, size);
                    output.write(frame);
                    done += size;
                }
            }
        };
    }

    @Override public void finishOutput() throws IOException { stream.output().write(new byte[]{0, 0}); }

    @Override public void close() {
        try {
            // Without this, the way might drop the last bytes together with the stream.
            stream.finishOutput();
        } catch (IOException alreadyOver) {
            // Then there is nothing left to send.
        }
        stream.close();
    }
}
