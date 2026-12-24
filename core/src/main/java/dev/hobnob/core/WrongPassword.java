package dev.hobnob.core;

import java.io.IOException;

/// Somebody at the door does not know its password.
final class WrongPassword extends IOException {

    WrongPassword() { super("not the door's password"); }
}
