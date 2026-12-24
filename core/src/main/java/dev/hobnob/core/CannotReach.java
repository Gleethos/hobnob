package dev.hobnob.core;

import dev.hobnob.api.Trouble;

/// A way did not lead to a host.
final class CannotReach extends Exception {

    private final transient Trouble trouble;

    CannotReach(Trouble.Kind kind, String details) {
        super(details, null, false, false);
        this.trouble = new Trouble(kind, details);
    }

    Trouble trouble() { return trouble; }
}
