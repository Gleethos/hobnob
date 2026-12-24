package dev.hobnob.core;

import dev.hobnob.api.HobnobTrouble;

import java.io.IOException;

/// The Tor program did not do what it should.
final class TorProblem extends IOException {

    private final transient HobnobTrouble trouble;

    TorProblem(HobnobTrouble.Kind kind, String details) {
        super(details);
        this.trouble = new HobnobTrouble(kind, details);
    }

    static TorProblem failed(String details) { return new TorProblem(HobnobTrouble.Kind.FAILED, details); }

    static TorProblem timedOut(String details) { return new TorProblem(HobnobTrouble.Kind.TIMED_OUT, details); }

    static String reason(Exception failed) {
        String message = failed.getMessage();
        return message == null || message.isBlank() ? failed.getClass().getSimpleName() : message;
    }

    HobnobTrouble trouble() { return trouble; }
}
