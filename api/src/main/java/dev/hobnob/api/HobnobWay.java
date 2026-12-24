package dev.hobnob.api;

/// How the bytes get from one device to the other. An app can tell the person what to expect of a connection.
public enum HobnobWay {

    /// Made for anything, also for a game or a call: as direct as the networks in between allow.
    FAST,

    /// Made to get through where the fast way does not. It may take a minute to connect, each new
    /// stream takes seconds to open, and everything arrives later. Good for messages, and for files if nobody
    /// is in a hurry.
    SLOW
}
