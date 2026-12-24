package dev.hobnob.api;

import java.nio.file.Path;
import java.util.Optional;

/// What a [Hobnob] is opened with. It stays the same until it is closed.
///
/// Most apps need [#of] and [#withSlowWayProgram].
///
/// @param identity       who this peer is
/// @param protocol       what this peer's app speaks with others
/// @param network        where to look for others
/// @param patience       how long to try each way to a host
/// @param slowWayProgram the program that makes the [slow way][Way#SLOW] on the [internet][Network.Internet],
///                       as an absolute path. It is not a part of the library, as some devices run
///                       programs only from where the app was installed; `docs/HOW-IT-WORKS.md` says where to get it.
///                       Without it there is only the fast way, which is less robust. Hobnob starts it only
///                       when it is needed: always while hosting, and as a guest once the fast way failed
public record Settings(Identity identity, Protocol protocol, Network network, Patience patience, Optional<Path> slowWayProgram) {

    /// The settings for the [internet][Network#internet()] with the [usual patience][Patience#DEFAULT],
    /// and without a program for the slow way.
    public static Settings of(Identity identity, Protocol protocol) {
        return new Settings(identity, protocol, Network.internet(), Patience.DEFAULT, Optional.empty());
    }

    /// The same with another [#network()].
    public Settings withNetwork(Network network) { return new Settings(identity, protocol, network, patience, slowWayProgram); }

    /// The same with another [#patience()].
    public Settings withPatience(Patience patience) { return new Settings(identity, protocol, network, patience, slowWayProgram); }

    /// The same with `program` as the [#slowWayProgram()].
    public Settings withSlowWayProgram(Path program) { return new Settings(identity, protocol, network, patience, Optional.of(program)); }
}
