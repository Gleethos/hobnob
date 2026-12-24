package dev.hobnob.core;

import dev.hobnob.api.Trouble;

import java.io.IOException;

/// The Tor program did not do what it should.
final class TorProblem extends IOException {

    private final transient Trouble trouble;

    TorProblem(Trouble.Kind kind, String details) {
        super(details);
        this.trouble = new Trouble(kind, details);
    }

    static TorProblem failed(String details) { return new TorProblem(Trouble.Kind.FAILED, details); }

    static TorProblem timedOut(String details) { return new TorProblem(Trouble.Kind.TIMED_OUT, details); }

    static String reason(Exception failed) {
        String message = failed.getMessage();
        return message == null || message.isBlank() ? failed.getClass().getSimpleName() : message;
    }

    Trouble trouble() { return trouble; }
}
