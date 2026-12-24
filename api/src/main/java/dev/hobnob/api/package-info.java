/// Hobnob as an app sees it: [dev.hobnob.api.Hobnob], which the app holds, the
/// [state][dev.hobnob.api.HobnobState] it reads, and the [commands][dev.hobnob.api.Command] it gives.
///
/// Apart from [dev.hobnob.api.Hobnob], everything here is an immutable value. The values use the JDK,
/// Sprouts and each other, and nothing else. None of them says which technology carries a connection:
/// that may change without changing an app.
///
/// ## Words
///
/// Each word means one thing throughout the API, and the names are made of them:
///
/// - **peer**: one running Hobnob, or one other device that runs one. A peer is found by its
///   [dev.hobnob.api.PeerId], wherever it is.
/// - **identity**: the secret that makes a peer who it is. Its [dev.hobnob.api.PeerId] is the part
///   that others may know. See [dev.hobnob.api.Identity].
/// - **host**: a peer that others can connect to. **Guest**: a peer that connects to a host. One peer
///   can be both at once.
/// - **listener**: an ordinary server socket that the host's app opened. Hobnob brings the guests
///   there. See [dev.hobnob.api.Listeners].
/// - **door**: a local address on the guest's device that leads to the host's listener. The guest's
///   app opens ordinary sockets to it. See [dev.hobnob.api.LocalDoor].
/// - **stream**: one such socket, from the guest's app through the door to the host's listener.
/// - **way**: how the bytes get from one device to the other. There is a **fast way**, and a
///   **slow way** for when the fast one does not work. See [dev.hobnob.api.Speed].
/// - **protocol**: the name of the language that the apps on both sides speak. See
///   [dev.hobnob.api.Protocol].
/// - **trouble**: why a way did not work. See [dev.hobnob.api.Trouble].
///
/// ## What is always true
///
/// - Everything between two devices is encrypted from end to end, on both ways. There is no setting
///   that turns this off. Only the last bit, between the app and Hobnob on the same device, is not.
/// - A guest that is connected is connected to the peer with the [dev.hobnob.api.PeerId] it asked
///   for, and to nobody else.
/// - The host does **not** know who a guest is. An app that cares lets its guests say so, for example
///   with a token or a password, over the connection, which is encrypted.
/// - Bytes that were sent and lost are never sent again by Hobnob. The app sees its socket end, and
///   knows best whether to repeat what it said.
@NullMarked
package dev.hobnob.api;

import org.jspecify.annotations.NullMarked;
