package dev.hobnob.core;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.time.Duration;

/// Leads one HTTP socket of the app to the host. The app keeps its socket for as long as it likes. A stream to the host, and the place at the [Door] that
/// goes with it, are there while a request is under way. After that, they may go to another socket that needs the place, and the next request gets new ones.
///
/// If the door ended the app's socket instead, it could happen in the very moment in which the app sends its next request there, and that would be lost.
final class HttpStream implements DuplexStream {

    /// A stream to the host, and its place, until they are given back.
    private static final class Lent {

        private final DuplexStream stream;
        private final DoorPlaces.Place place;
        private volatile boolean isReturned = false;

        Lent(DuplexStream stream, DoorPlaces.Place place) {
            this.stream = stream;
            this.place = place;
        }

        void giveBack() {
            // Whoever reads from the stream has to know why it ends.
            isReturned = true;
            stream.close();
            place.close();
        }
    }

    /// HTTP clients keep their side open until they have the answer. One that has finished has most likely given up.
    private static final Duration PATIENCE_WHEN_APP_HAS_FINISHED = Duration.ofSeconds(1);

    private final Link link;
    private final DoorPlaces places;
    private final HttpAnswers answers = new HttpAnswers(this::isUnused);

    /// What the latest request got.
    private @Nullable Lent lent = null;
    private boolean isFinished = false;
    private volatile boolean hasHostEnded = false;

    HttpStream(Link link, DoorPlaces places) {
        this.link = link;
        this.places = places;
    }

    /// Begins a request, before anything of it is passed on.
    ///
    /// @throws NoPlace when others needed all places for too long
    void begin(String method) throws IOException, InterruptedException {
        if (hasHostEnded) throw new IOException("the host has ended the socket");
        // From here on, nobody takes the socket for unused.
        answers.isAsked(method);
        Lent before = latest();
        if (before != null) {
            if (before.place.goesOn()) return;
            before.giveBack();
        }
        DoorPlaces.Place place = places.take();
        DuplexStream stream = null;
        try {
            stream = link.open();
        } finally {
            if (stream == null) place.close();
        }
        lend(new Lent(stream, place));
    }

    /// The request has been passed on completely.
    void end() { answers.isAskedCompletely(); }

    /// The app wants its socket to end once this request is answered.
    void isLast() { answers.isAskedForTheLastTime(); }

    /// The app goes on in another protocol, so that nobody knows any more when the socket is unused.
    void changeProtocol() { answers.isSomethingElse(); }

    /// The app sends no more requests, and only waits for what the host still has to say.
    void onlyWaits() {
        Lent last = latest();
        if (last != null) last.place.onlyWaits(last::giveBack, PATIENCE_WHEN_APP_HAS_FINISHED);
    }

    private void isUnused() {
        Lent unused = latest();
        if (unused != null) unused.place.rests(unused::giveBack);
    }

    private synchronized @Nullable Lent latest() { return lent; }

    private void lend(Lent next) throws IOException {
        synchronized (this) {
            if (!isFinished) {
                lent = next;
                notifyAll();
                return;
            }
        }
        next.giveBack();
        throw new IOException("the socket was closed");
    }

    /// What to read from now, or null when nothing will come any more.
    private synchronized @Nullable Lent awaitLent() throws InterruptedIOException {
        while (lent == null || lent.isReturned) {
            if (isFinished) return null;
            try {
                wait();
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("closing");
            }
        }
        return lent;
    }

    @Override public InputStream input() {
        return new InputStream() {
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] into, int offset, int length) throws IOException {
                // Whoever comes back for more has passed on what was there before.
                answers.isDelivered();
                for (Lent from = awaitLent(); from != null; from = awaitLent()) {
                    int read;
                    try {
                        read = from.stream.input().read(into, offset, length);
                    } catch (IOException cut) {
                        if (from.isReturned) continue;
                        throw cut;
                    }
                    if (read > 0) {
                        from.place.isHeardOf();
                        answers.hear(into, offset, read);
                    }
                    if (read >= 0) return read;
                    if (from.isReturned) continue;
                    // Nothing can be answered here any more, so others may have it, also when the app keeps its socket open. But the host
                    // may still want the rest of what the app is sending.
                    hasHostEnded = true;
                    if (!answers.isBeingAsked()) from.giveBack();
                    return read;
                }
                return -1;
            }
        };
    }

    /// Leads to the stream of the request that was [begun][#begin] last.
    @Override public OutputStream output() {
        return new OutputStream() {
            @Override public void write(int one) throws IOException { write(new byte[]{(byte) one}, 0, 1); }
            @Override public void write(byte[] from, int offset, int length) throws IOException { current().stream.output().write(from, offset, length); }
            @Override public void flush() throws IOException { current().stream.output().flush(); }
        };
    }

    private Lent current() throws IOException {
        Lent current = latest();
        if (current == null) throw new IOException("no request has begun");
        return current;
    }

    @Override public void finishOutput() throws IOException {
        Lent last;
        synchronized (this) {
            isFinished = true;
            notifyAll();
            last = lent;
        }
        if (last != null && !last.isReturned) last.stream.finishOutput();
    }

    @Override public void close() {
        Lent last;
        synchronized (this) {
            isFinished = true;
            notifyAll();
            last = lent;
        }
        if (last != null) last.giveBack();
    }
}
