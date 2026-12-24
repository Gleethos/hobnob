package dev.hobnob.api;

/// One peer, as an app holds it: a state to read, and commands to give.
///
/// An app gets one from `HobnobCore.open(settings)`, in the module `core`. It tells it to [host][HobnobCommand.StartHosting], to
/// [connect][HobnobCommand.Connect] to another peer, or both, and reads in the [state][#state()] how that
/// goes. What the app and its peers say to each other goes through ordinary sockets, whose local
/// addresses are in the state.
///
/// ```java
/// // Ada lets others play chess with the program that listens at 127.0.0.1:5000.
/// var ada = HobnobCore.open(HobnobSettings.of(secret, HobnobProtocol.bytes("my-chess/1")));
/// ada.tell(new HobnobCommand.StartHosting(HobnobListeners.at(new InetSocketAddress("127.0.0.1", 5000))));
/// show(ada.state().self().text()); // Ben needs this, for example as a QR code.
///
/// // Ben connects to her, wherever the two are.
/// ben.watch(() -> show(ben.state().connectionTo(new HobnobPeerId(textFromAda))));
/// ben.tell(new HobnobCommand.Connect(new HobnobPeerId(textFromAda)));
/// ```
///
/// Every method may be called from any thread. A Hobnob that is closed stays closed.
public interface Hobnob extends AutoCloseable {

    /// Everything there is to know, as it is now.
    HobnobState state();

    /// Carries out `command`.
    ///
    /// This does not wait for the network. What the command changes at once, such as that a
    /// connection is being made, is in [#state()] when this returns. The rest goes on afterwards, and
    /// changes the state as it gets on.
    ///
    /// A command that has nothing to do, such as disconnecting from a peer that is not connected,
    /// changes nothing. This is not a mistake: the state may have changed since the app read it.
    /// After [#close()], no command has anything to do.
    void tell(HobnobCommand command);

    /// Calls `whenChanged` after the state changed, until the [Subscription] is closed. It is not called for the state as it is
    /// now, so an app watches first, and gives commands then.
    ///
    /// It is called on a thread of Hobnob's, one call at a time, and several changes may lead to one
    /// call. It is not given the state, on purpose: it reads [#state()], which is then the newest. A
    /// slow or failing `whenChanged` holds up no connection, only the next call. An app with a window passes the
    /// call on to the thread that draws it.
    Subscription watch(Runnable whenChanged);

    /// Ends every connection, and stops hosting.
    ///
    /// When this returns, nobody reaches the app's [listeners][HobnobListeners] through Hobnob any more, so
    /// their ports can be used for something else, and no program that Hobnob started is running.
    /// This may take a few seconds. What the app has just sent and its peer has not answered yet may be
    /// lost. Closing again does nothing.
    @Override void close();

    /// What [#watch] began, until it is closed.
    interface Subscription extends AutoCloseable {
        @Override void close();
    }
}
