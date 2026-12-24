package dev.hobnob.core;

import java.io.IOException;

/// All places at the door are taken, and none became free in time.
final class NoPlace extends IOException {

    NoPlace() { super("the app has too many sockets open"); }
}
