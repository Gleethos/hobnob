package dev.hobnob.core;

import dev.hobnob.api.HobnobPeerId;
import dev.hobnob.api.HobnobReadiness;

import java.net.InetSocketAddress;
import java.util.function.Consumer;

/// One technology that gets bytes from one device to another. A [dev.hobnob.api.Hobnob] has two: a fast
/// one, and a slow one for when the fast one fails. Everything that is special about a technology is
/// behind this interface, so that another one can take its place.
interface Transport extends AutoCloseable {

    /// Whether there is any sense in trying. When not, trying says why.
    default boolean isAvailable() { return true; }

    /// Connects to `host`. Takes as long as the settings' patience says, and tries once.
    Link reach(HobnobPeerId host) throws CannotReach, InterruptedException;

    /// Lets guests in and brings them to `listener`, until the result is closed. Returns at once, and
    /// goes on in the background, trying again when it fails. When the result's `close()` returns, no
    /// guest reaches `listener` this way any more.
    ///
    /// @param report hears how it goes, each time that changes
    Entrance letGuestsIn(InetSocketAddress listener, Consumer<HobnobReadiness> report);

    /// Releases what the links share. They are closed before.
    @Override default void close() {}

    /// What [#letGuestsIn] began.
    interface Entrance extends AutoCloseable {
        @Override void close();
    }
}
