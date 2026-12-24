package dev.hobnob.api;

import java.nio.file.Path;
import java.util.Optional;

/// What a [Hobnob] is opened with. It stays the same until it is closed.
///
/// Most apps need [#of] and [#withSlowWayProgram].
///
/// @param secret         what makes this peer who it is
/// @param protocol       what this peer's app speaks with others
/// @param network        where to look for others
/// @param patience       how long to try each way to a host
/// @param slowWayProgram the program that makes the [slow way][HobnobWay#SLOW] on the [internet][HobnobNetwork.Internet],
///                       as an absolute path. It is not a part of the library, as some devices run
///                       programs only from where the app was installed; `docs/HOW-IT-WORKS.md` says where to get it.
///                       Without it there is only the fast way, which is less robust. Hobnob starts it only
///                       when it is needed: always while hosting, and as a guest once the fast way failed
public record HobnobSettings(HobnobPeerSecret secret, HobnobProtocol protocol, HobnobNetwork network, HobnobPatience patience, Optional<Path> slowWayProgram) {

    /// The settings for the [internet][HobnobNetwork#internet()] with the [usual patience][HobnobPatience#DEFAULT],
    /// and without a program for the slow way.
    public static HobnobSettings of(HobnobPeerSecret secret, HobnobProtocol protocol) {
        return new HobnobSettings(secret, protocol, HobnobNetwork.internet(), HobnobPatience.DEFAULT, Optional.empty());
    }

    /// The same with another [#network()].
    public HobnobSettings withNetwork(HobnobNetwork network) { return new HobnobSettings(secret, protocol, network, patience, slowWayProgram); }

    /// The same with another [#patience()].
    public HobnobSettings withPatience(HobnobPatience patience) { return new HobnobSettings(secret, protocol, network, patience, slowWayProgram); }

    /// The same with `program` as the [#slowWayProgram()].
    public HobnobSettings withSlowWayProgram(Path program) { return new HobnobSettings(secret, protocol, network, patience, Optional.of(program)); }
}
