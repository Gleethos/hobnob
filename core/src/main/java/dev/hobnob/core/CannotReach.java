package dev.hobnob.core;

import dev.hobnob.api.HobnobTrouble;

/// A way did not lead to a host.
final class CannotReach extends Exception {

    private final transient HobnobTrouble trouble;

    CannotReach(HobnobTrouble.Kind kind, String details) {
        super(details, null, false, false);
        this.trouble = new HobnobTrouble(kind, details);
    }

    HobnobTrouble trouble() { return trouble; }
}
