package dev.hobnob.core;

import java.io.IOException;

/// The other side is there, but speaks another [dev.hobnob.api.HobnobProtocol].
final class OtherProtocol extends IOException {

    OtherProtocol() { super("the other side speaks another protocol"); }
}
