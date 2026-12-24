/// Hobnob as an app sees it: [dev.hobnob.api.Hobnob], which the app holds, the
/// [state][dev.hobnob.api.HobnobState] it reads, and the [commands][dev.hobnob.api.HobnobCommand] it gives.
/// An app gets a Hobnob from `HobnobCore.open(settings)`, in the module `core`, and needs nothing else from there.
///
/// Apart from [dev.hobnob.api.Hobnob], everything here is an immutable value. The values use the JDK, each other and
/// [Sprouts](https://github.com/globaltcad/sprouts), a library with collections that cannot be changed.
/// None of them says which technology carries a connection: that may change without changing an app.
///
/// ## Words
///
/// Each word means one thing throughout the API, and the names are made of them. The types have `Hobnob` before the word, so
/// that a reader who comes across one in an app knows where it belongs:
///
/// - **peer**: one running Hobnob, on this device or on another. Others find it by its [dev.hobnob.api.HobnobPeerId],
///   wherever it is.
/// - **secret**: what makes a peer who it is, and what nobody else may have. The [dev.hobnob.api.HobnobPeerId], which
///   others may know, follows from it. See [dev.hobnob.api.HobnobPeerSecret].
/// - **host**: a peer that others can connect to. **Guest**: a peer that connects to a host. One peer
///   can be both at once.
/// - **listener**: an ordinary server socket that the host's app opened. Hobnob brings the guests
///   there. See [dev.hobnob.api.HobnobListeners].
/// - **door**: a local address on the guest's device that leads to the host's listener. The guest's
///   app opens ordinary sockets to it. See [dev.hobnob.api.HobnobDoor].
/// - **stream**: one such socket, from the guest's app through the door to the host's listener.
/// - **way**: how the bytes get from one device to the other. There is a **fast way**, and a
///   **slow way** for when the fast one does not work. See [dev.hobnob.api.HobnobWay].
/// - **protocol**: the name of the language that the apps on both sides speak. See
///   [dev.hobnob.api.HobnobProtocol].
/// - **network**: the world in which peers look for each other, which is the internet or, to try something out, this device
///   alone. An **obstacle** is something that gets in the way there. See [dev.hobnob.api.HobnobNetwork].
/// - **patience**: how long a guest tries each way. See [dev.hobnob.api.HobnobPatience].
/// - **trouble**: why a way did not work. See [dev.hobnob.api.HobnobTrouble].
///
/// ## What is always true
///
/// - Everything between two devices is encrypted from end to end, on both ways. There is no setting
///   that turns this off. Only the last step, between the app and Hobnob on the same device, is not.
/// - A guest that is connected is connected to the peer with the [dev.hobnob.api.HobnobPeerId] it asked
///   for, and to nobody else.
/// - The host does **not** know who a guest is. An app that cares lets its guests say so, for example
///   with a token or a password, over the connection, which is encrypted.
/// - Bytes that were sent and lost are never sent again by Hobnob. The app sees its socket end, and
///   knows best whether to repeat what it said.
@NullMarked
package dev.hobnob.api;

import org.jspecify.annotations.NullMarked;
