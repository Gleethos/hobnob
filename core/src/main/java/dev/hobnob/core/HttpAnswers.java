package dev.hobnob.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Queue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Listens to what a web server answers on one socket, to know when the socket is unused: everything was answered, and the client may or
/// may not send another request later. Most clients keep such a socket for a while.
///
/// It only listens, and changes nothing. When it does not understand an answer (RFC 9112, section 6.3), it takes the socket for used from then on.
final class HttpAnswers {

    private enum Next { HEAD, BODY, CHUNK_LENGTH, CHUNK, TRAILER, ANYTHING }

    private static final int MOST_BYTES_IN_LINE = 64 * 1024;
    private static final Pattern STATUS = Pattern.compile("HTTP/1\\.1 ([1-9][0-9]{2})( .*)?");
    private static final Pattern LENGTH = Pattern.compile("[0-9]{1,18}");
    private static final Pattern CHUNK_LENGTH = Pattern.compile("([0-9a-fA-F]{1,15})\\s*(;.*)?");

    private static final Pattern CLOSE = Pattern.compile("(?i)(^|[\\s,])close($|[\\s,])");

    private final Runnable whenUnused;
    private final Queue<String> unansweredMethods = new ArrayDeque<>();
    private boolean isAsking = false;
    private boolean isDelivered = true;

    private Next next = Next.HEAD;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private long bytesLeft = 0;
    private int status = 0;
    private long length = -1;
    private boolean isInChunks = false;
    private boolean isLast = false;

    HttpAnswers(Runnable whenUnused) { this.whenUnused = whenUnused; }

    /// A request begins, and nothing of it has been passed on yet.
    synchronized void isAsked(String method) {
        isAsking = true;
        unansweredMethods.add(method);
    }

    /// The request has been passed on completely.
    synchronized void isAskedCompletely() {
        isAsking = false;
        tellWhenUnused();
    }

    /// Whether a request has begun and is not complete yet.
    synchronized boolean isBeingAsked() { return isAsking; }

    /// The client goes on in another protocol.
    synchronized void isSomethingElse() { next = Next.ANYTHING; }

    /// The client wants the socket to end after the answer, and may wait for that. So the socket stays used until it does.
    synchronized void isAskedForTheLastTime() { isLast = true; }

    /// Whether a header `Connection` with this value says that the socket ends after the answer (RFC 9112, section 9.6).
    private static boolean isClosing(String value) { return CLOSE.matcher(value).find(); }

    /// Everything that was heard has got to the client.
    synchronized void isDelivered() {
        isDelivered = true;
        tellWhenUnused();
    }

    private void tellWhenUnused() {
        boolean isBetweenAnswers = next == Next.HEAD && status == 0 && line.size() == 0;
        if (isBetweenAnswers && unansweredMethods.isEmpty() && !isAsking && !isLast && isDelivered) whenUnused.run();
    }

    /// The host says this, and it is on its way to the client.
    synchronized void hear(byte[] bytes, int offset, int count) {
        isDelivered = false;
        for (int i = offset; i < offset + count; ) {
            switch (next) {
                case ANYTHING -> { return; }
                case BODY, CHUNK -> {
                    int skipped = (int) Math.min(bytesLeft, offset + count - i);
                    i += skipped;
                    bytesLeft -= skipped;
                    if (bytesLeft > 0) continue;
                    if (next == Next.CHUNK) next = Next.CHUNK_LENGTH;
                    else isAnswered();
                }
                case HEAD, CHUNK_LENGTH, TRAILER -> {
                    byte one = bytes[i++];
                    line.write(one);
                    if (one == '\n') {
                        String text = FirstLine.withoutEnd(line.toString(StandardCharsets.ISO_8859_1));
                        line.reset();
                        hearLine(text);
                    } else if (line.size() == MOST_BYTES_IN_LINE) {
                        next = Next.ANYTHING;
                    }
                }
            }
        }
    }

    private void hearLine(String text) {
        if (next == Next.CHUNK_LENGTH) {
            Matcher chunk = CHUNK_LENGTH.matcher(text);
            if (!chunk.matches()) {
                next = Next.ANYTHING;
                return;
            }
            long bytes = Long.parseLong(chunk.group(1), 16);
            // Each chunk ends with a line's end.
            bytesLeft = bytes + 2;
            next = bytes == 0 ? Next.TRAILER : Next.CHUNK;
        } else if (next == Next.TRAILER) {
            if (text.isEmpty()) isAnswered();
        } else if (status == 0) {
            Matcher first = STATUS.matcher(text);
            if (first.matches()) status = Integer.parseInt(first.group(1));
            else next = Next.ANYTHING;
        } else if (text.isEmpty()) {
            endHead();
        } else {
            hearHeader(text);
        }
    }

    private void hearHeader(String text) {
        int colon = text.indexOf(':');
        if (colon < 0) return;
        String value = text.substring(colon + 1).strip().toLowerCase(Locale.ROOT);
        switch (text.substring(0, colon).strip().toLowerCase(Locale.ROOT)) {
            case "transfer-encoding" -> {
                if (value.equals("chunked")) isInChunks = true;
                else next = Next.ANYTHING;
            }
            case "content-length" -> {
                if (LENGTH.matcher(value).matches()) length = Long.parseLong(value);
                else next = Next.ANYTHING;
            }
            case "connection" -> {
                if (isClosing(value)) isLast = true;
            }
            default -> { }
        }
    }

    private void endHead() {
        boolean isForAnother = status == 101;
        boolean isOnlyTheBeginning = status < 200;
        boolean hasNoBody = status == 204 || status == 304 || "HEAD".equals(unansweredMethods.peek());
        long bytes = length;
        boolean chunks = isInChunks;
        status = 0;
        length = -1;
        isInChunks = false;
        if (isForAnother || unansweredMethods.isEmpty()) next = Next.ANYTHING;
        else if (isOnlyTheBeginning) next = Next.HEAD;
        else if (hasNoBody) isAnswered();
        else if (chunks) next = Next.CHUNK_LENGTH;
        else if (bytes == 0) isAnswered();
        else if (bytes > 0) {
            bytesLeft = bytes;
            next = Next.BODY;
        } else {
            // The end of the socket is the end of this answer.
            next = Next.ANYTHING;
        }
    }

    private void isAnswered() {
        unansweredMethods.remove();
        next = Next.HEAD;
    }
}
