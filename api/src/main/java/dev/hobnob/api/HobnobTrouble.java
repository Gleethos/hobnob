package dev.hobnob.api;

/// Why a way did not work.
///
/// @param kind    what an app can tell the person
/// @param details the same in technical words, for a log or a report about a bug. They may name the
///                technology behind a way and change with any version, so an app does not decide
///                anything by them
public record HobnobTrouble(Kind kind, String details) {

    /// What went wrong, as far as an app needs to know.
    public enum Kind {

        /// There was no answer in time. The peer may be offline, or something in between blocks this way.
        TIMED_OUT,

        /// It ended with an error, for example because nobody with this [HobnobPeerId] was found.
        FAILED,

        /// The host is there, but it speaks another [HobnobProtocol]. This is likely when the app is older on one of the two devices than on the other.
        OTHER_PROTOCOL,

        /// This way cannot be used on this device at all, because a part of Hobnob is missing here:
        /// the [slow way's program][HobnobSettings#slowWayProgram()], or a library for this kind of device.
        UNAVAILABLE
    }
}
