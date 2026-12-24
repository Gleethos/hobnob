package dev.hobnob.core;

import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/// Passes on what an HTTP/1.1 client sends on one socket, and takes the door's password out of the path of
/// each request. Everything else stays as it is, byte for byte.
///
/// Most clients send several requests on one socket. To find where the next one begins, this has to know where the
/// one before ends, and so it reads the headers that say so (RFC 9112, section 6).
final class HttpRequests {

    private static final int MOST_BYTES_IN_HEAD = 1024 * 1024;
    private static final Pattern LENGTH = Pattern.compile("[0-9]{1,18}");
    private static final Pattern CHUNK_LENGTH = Pattern.compile("[0-9a-fA-F]{1,15}");

    private final DoorPassword password;
    private final InputStream client;
    private final OutputStream host;

    HttpRequests(DoorPassword password, InputStream client, OutputStream host) {
        this.password = password;
        this.client = new BufferedInputStream(client, 16 * 1024);
        this.host = host;
    }

    /// What comes after the head of a request.
    private sealed interface Body {
        record OfLength(long bytes) implements Body {}
        record InChunks() implements Body {}
        /// The two sides go on in another protocol, such as WebSocket, or it is not clear what comes.
        record Anything() implements Body {}
    }

    /// Passes on requests until the client sends no more.
    ///
    /// @param firstLine the first line of the first request, which was read already
    void passOn(String firstLine) throws IOException {
        for (String requestLine = firstLine; requestLine != null; requestLine = nextRequestLine()) {
            switch (passOnHead(requestLine)) {
                case Body.OfLength(long bytes) -> passOn(bytes);
                case Body.InChunks() -> passOnChunks();
                case Body.Anything() -> {
                    client.transferTo(host);
                    return;
                }
            }
        }
    }

    private Body passOnHead(String requestLine) throws IOException {
        var head = new ByteArrayOutputStream();
        head.write(password.takeOutOfRequestLine(requestLine));
        Body body = new Body.OfLength(0);
        for (String line = readLine(); !line.isBlank(); line = readLine()) {
            if (head.size() + line.length() > MOST_BYTES_IN_HEAD) throw new IOException("the head of the request is too long");
            head.write(bytesOf(line));
            body = bodyAccordingTo(line, body);
        }
        head.write(bytesOf("\r\n"));
        host.write(head.toByteArray());
        return body;
    }

    /// @param known what the headers before said
    private static Body bodyAccordingTo(String header, Body known) {
        int colon = header.indexOf(':');
        if (colon < 0) return known;
        String value = header.substring(colon + 1).strip().toLowerCase(Locale.ROOT);
        return switch (header.substring(0, colon).toLowerCase(Locale.ROOT)) {
            // Java's client asks for HTTP/2 this way, but goes on with HTTP/1.1 when the server does not answer that.
            case "upgrade" -> value.equals("h2c") ? known : new Body.Anything();
            case "transfer-encoding" -> known instanceof Body.Anything ? known : new Body.InChunks();
            case "content-length" -> {
                if (!(known instanceof Body.OfLength)) yield known;
                yield LENGTH.matcher(value).matches() ? new Body.OfLength(Long.parseLong(value)) : new Body.Anything();
            }
            default -> known;
        };
    }

    private void passOn(long bytes) throws IOException {
        byte[] some = new byte[16 * 1024];
        for (long left = bytes; left > 0; ) {
            int read = client.read(some, 0, (int) Math.min(some.length, left));
            if (read < 0) throw new EOFException("it ended within a request");
            host.write(some, 0, read);
            left -= read;
        }
    }

    private void passOnChunks() throws IOException {
        long length;
        do {
            String line = readLine();
            host.write(bytesOf(line));
            length = chunkLength(line);
            // Each chunk ends with a line's end, and the last one is empty.
            if (length > 0) passOn(length + 2);
        } while (length > 0);
        String trailer;
        do {
            trailer = readLine();
            host.write(bytesOf(trailer));
        } while (!trailer.isBlank());
    }

    private static long chunkLength(String line) throws IOException {
        String length = line.split(";", 2)[0].strip();
        if (!CHUNK_LENGTH.matcher(length).matches()) throw new IOException("not the length of a chunk");
        return Long.parseLong(length, 16);
    }

    /// The first line of the next request, or null when there is none.
    private @Nullable String nextRequestLine() throws IOException {
        String line;
        do {
            client.mark(1);
            if (client.read() < 0) return null;
            client.reset();
            line = FirstLine.withoutEnd(readLine());
            // Some old clients send an empty line after a request (RFC 9112, section 2.2).
        } while (line.isEmpty());
        return line;
    }

    /// The next line, with its end, so that it can be passed on as it is.
    private String readLine() throws IOException {
        var line = new ByteArrayOutputStream();
        int next;
        do {
            next = client.read();
            if (next < 0) throw new EOFException("it ended within a request");
            if (line.size() == MOST_BYTES_IN_HEAD) throw new IOException("a line of the request is too long");
            line.write(next);
        } while (next != '\n');
        return line.toString(StandardCharsets.ISO_8859_1);
    }

    private static byte[] bytesOf(String line) { return line.getBytes(StandardCharsets.ISO_8859_1); }
}
