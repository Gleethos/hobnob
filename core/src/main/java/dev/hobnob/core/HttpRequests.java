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
/// each request, and out of its headers, where a browser may repeat the path. It also leaves out the offer to go on with HTTP/2 on the same socket, which Java's client makes in its first request, as
/// it could not find the password in there. Everything else stays as it is, byte for byte.
///
/// Most clients send several requests on one socket. To find where the next one begins, this has to know where the
/// one before ends, and so it reads the headers that say so (RFC 9112, section 6). Where they are ambiguous, the host's
/// server might read them in another way, so such a request ends the socket.
final class HttpRequests {

    private static final int MOST_BYTES_IN_HEAD = 1024 * 1024;
    private static final int MOST_LETTERS_IN_METHOD = 32;
    private static final Pattern OFFER_OF_HTTP2 = Pattern.compile("(?i)(upgrade:\\s*h2c|http2-settings:.*)\\s*");
    private static final Pattern LAST_REQUEST = Pattern.compile("(?i)connection:(.*[\\s,])?close([\\s,].*)?\\s*");
    private static final Pattern LENGTH = Pattern.compile("[0-9]{1,18}");
    private static final Pattern CHUNK_LENGTH = Pattern.compile("[0-9a-fA-F]{1,15}");

    private final DoorPassword password;
    private final InputStream client;
    private final OutputStream host;
    private final HttpStream stream;

    /// @param host   writes to `stream`
    /// @param stream has to know when a request begins, and when it has been passed on
    HttpRequests(DoorPassword password, InputStream client, OutputStream host, HttpStream stream) {
        this.stream = stream;
        this.password = password;
        this.client = new BufferedInputStream(client, 16 * 1024);
        this.host = host;
    }

    /// What comes after the head of a request.
    private sealed interface Body {
        record OfLength(long bytes) implements Body {}
        record InChunks() implements Body {}
        /// The client asked to go on in another protocol, such as WebSocket, and the host decides about that.
        record AnotherProtocol() implements Body {}
    }

    /// Passes on requests until the client sends no more.
    ///
    /// @param firstLine the first line of the first request, which was read already
    void passOn(String firstLine) throws IOException, InterruptedException {
        for (String requestLine = firstLine; requestLine != null; requestLine = nextRequestLine()) {
            stream.begin(requestLine.split(" ", 2)[0]);
            switch (passOnHead(requestLine)) {
                case Body.OfLength(long bytes) -> passOn(bytes);
                case Body.InChunks() -> passOnChunks();
                case Body.AnotherProtocol() -> {
                    stream.end();
                    if (!isNextARequest()) {
                        stream.changeProtocol();
                        client.transferTo(host);
                        return;
                    }
                }
            }
            stream.end();
        }
    }

    private Body passOnHead(String requestLine) throws IOException {
        var head = new ByteArrayOutputStream();
        head.write(password.takeOutOfRequestLine(requestLine));
        @Nullable Body body = null;
        for (String line = readLine(); !line.isBlank(); line = readLine()) {
            if (head.size() + line.length() > MOST_BYTES_IN_HEAD) throw new IOException("the head of the request is too long");
            if (OFFER_OF_HTTP2.matcher(line).matches()) continue;
            if (line.startsWith(" ") || line.startsWith("\t")) throw new IOException("a header that goes on in the next line");
            head.write(password.takeOutOfHeader(line));
            if (LAST_REQUEST.matcher(line).matches()) stream.isLast();
            body = bodyAccordingTo(line, body);
        }
        head.write(bytesOf("\r\n"));
        host.write(head.toByteArray());
        return body == null ? new Body.OfLength(0) : body;
    }

    /// @param known what the headers before said, or null if they said nothing
    private static @Nullable Body bodyAccordingTo(String header, @Nullable Body known) throws IOException {
        int colon = header.indexOf(':');
        if (colon < 0) return known;
        String value = header.substring(colon + 1).strip().toLowerCase(Locale.ROOT);
        @Nullable Body body = switch (header.substring(0, colon).strip().toLowerCase(Locale.ROOT)) {
            case "upgrade" -> new Body.AnotherProtocol();
            case "transfer-encoding" -> {
                if (!value.equals("chunked")) throw new IOException("a body in a form that Hobnob does not know");
                yield new Body.InChunks();
            }
            case "content-length" -> {
                if (!LENGTH.matcher(value).matches()) throw new IOException("not the length of a body");
                yield new Body.OfLength(Long.parseLong(value));
            }
            default -> null;
        };
        if (body == null || body.equals(known)) return known;
        if (known == null || body instanceof Body.AnotherProtocol) return body;
        if (known instanceof Body.AnotherProtocol) return known;
        throw new IOException("headers that contradict each other about the body");
    }

    /// Whether the client goes on with another request through this door, because the host has declined another
    /// protocol. Nothing in another protocol begins like that, as only the app knows the password. This waits
    /// for no more bytes than it needs to be sure.
    private boolean isNextARequest() throws IOException {
        String prefix = " " + password.pathPrefix();
        client.mark(MOST_LETTERS_IN_METHOD + prefix.length());
        try {
            int next = client.read();
            for (int letters = 0; next >= 'A' && next <= 'Z' && letters < MOST_LETTERS_IN_METHOD - 1; letters++) next = client.read();
            for (int i = 0; i < prefix.length(); i++) {
                if (next != prefix.charAt(i)) return false;
                if (i < prefix.length() - 1) next = client.read();
            }
            return true;
        } finally {
            client.reset();
        }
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
