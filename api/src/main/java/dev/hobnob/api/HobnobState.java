package dev.hobnob.api;

import sprouts.Association;

import java.util.Optional;

/// Everything an app can know about its [Hobnob] at one moment.
///
/// @param self        who this peer is. Others connect to it with this
/// @param hosting     whether others can connect to this peer, and how well that works
/// @param connections every peer this one was told to [connect][HobnobCommand.Connect] to and not yet to
///                    [disconnect][HobnobCommand.Disconnect] from, with how that goes. Guests are not in here.
///                    To go through them: `for (var entry : connections) show(entry.first(), entry.second())`
public record HobnobState(HobnobPeerId self, HobnobHosting hosting, Association<HobnobPeerId, HobnobConnection> connections) {

    /// How the connection to `host` is; empty when this peer was not told to connect to it.
    public Optional<HobnobConnection> connectionTo(HobnobPeerId host) { return connections.get(host); }
}
