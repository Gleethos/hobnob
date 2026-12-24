package dev.hobnob.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/// Reads the first line that comes in, and not a byte more, as the rest belongs to somebody else.
final class FirstLine {

    private static final int MOST_BYTES = 8192;

    private FirstLine() {}

    /// The line without its end, which is `\n` or `\r\n`.
    static String read(Socket socket, Duration atMost) throws IOException {
        long deadline = System.nanoTime() + atMost.toNanos();
        InputStream input = socket.getInputStream();
        try {
            return read(() -> {
                long left = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
                if (left <= 0) throw new SocketTimeoutException("the first line took too long");
                socket.setSoTimeout((int) left);
                return input.read();
            });
        } finally {
            if (!socket.isClosed()) socket.setSoTimeout(0);
        }
    }

    static String read(InputStream input) throws IOException { return read(input::read); }

    private static String read(ByteSource source) throws IOException {
        var line = new ByteArrayOutputStream();
        for (int next = source.read(); next != '\n'; next = source.read()) {
            if (next < 0) throw new EOFException("it ended before its first line did");
            if (line.size() == MOST_BYTES) throw new IOException("the first line is too long");
            line.write(next);
        }
        return withoutEnd(line.toString(StandardCharsets.ISO_8859_1));
    }

    static String withoutEnd(String line) {
        String text = line.endsWith("\n") ? line.substring(0, line.length() - 1) : line;
        return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
    }

    private interface ByteSource {
        int read() throws IOException;
    }
}
