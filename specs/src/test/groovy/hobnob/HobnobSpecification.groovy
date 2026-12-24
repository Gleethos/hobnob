package hobnob

import dev.hobnob.api.Command
import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Hosting
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.LocalDoor
import dev.hobnob.api.Network
import dev.hobnob.api.Patience
import dev.hobnob.api.PeerId
import dev.hobnob.api.Protocol
import dev.hobnob.api.Readiness
import dev.hobnob.api.Settings
import dev.hobnob.core.HobnobCore
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.concurrent.PollingConditions

import java.nio.file.Path
import java.time.Duration

/**
 * What the scenarios have in common: a small world on this device, in which each of them opens its peers. They
 * use nothing of Hobnob's but its public types, as an app does.
 */
abstract class HobnobSpecification extends Specification {

    static final Protocol CHESS = Protocol.bytes('chess/1')
    static final Protocol RECIPES = Protocol.http('recipes/1')

    /** Short, as here a way that works answers at once. */
    static final Patience IMPATIENT = new Patience(Duration.ofMillis(400), Duration.ofMillis(400))

    @TempDir Path noticeBoard
    PollingConditions soon = new PollingConditions(timeout: 20, delay: 0.02)

    private final List<AutoCloseable> toClose = []

    def cleanup() { toClose.reverse().each { it.close() } }

    /** Has `resource` closed after the scenario. */
    def <T extends AutoCloseable> T closedLater(T resource) {
        toClose << resource
        return resource
    }

    Network getThisDevice() { Network.onThisDevice(noticeBoard) }

    /** Opens a peer that belongs to `identity`. */
    Hobnob open(Identity identity, Protocol protocol, Network network = thisDevice, Patience patience = Patience.DEFAULT) {
        open(Settings.of(identity, protocol).withNetwork(network).withPatience(patience))
    }

    Hobnob open(Settings settings) { closedLater(HobnobCore.open(settings)) }

    /** Tells `peer` to host, and waits until both ways in are ready. */
    void startHosting(Hobnob peer, Listeners listeners) {
        peer.tell(new Command.StartHosting(listeners))
        soon.eventually {
            assert (peer.state().hosting() as Hosting.On).fastWay() == new Readiness.Ready()
            assert (peer.state().hosting() as Hosting.On).slowWay() == new Readiness.Ready()
        }
    }

    /** Tells `guest` to connect to `host`, and waits for how that ends. */
    Connection connect(Hobnob guest, PeerId host) {
        guest.tell(new Command.Connect(host))
        return outcome(guest, host)
    }

    /** How the attempt of `guest` to reach `host` ended, once it did. */
    Connection outcome(Hobnob guest, PeerId host) {
        soon.eventually { assert !(guest.state().connectionTo(host).get() instanceof Connection.Connecting) }
        return guest.state().connectionTo(host).get()
    }

    /** Opens a socket through `door`, past its password. */
    Socket enter(LocalDoor.Bytes door) {
        var socket = closedLater(new Socket(door.address().address, door.address().port))
        socket.soTimeout = 10_000
        socket.outputStream.write(door.greeting())
        return socket
    }

    /** What comes out of `socket` until the other side sends no more. */
    static String readAll(Socket socket) { new String(socket.inputStream.readAllBytes(), 'UTF-8') }

    static void say(Socket socket, String text) {
        socket.outputStream.write(text.getBytes('UTF-8'))
        socket.outputStream.flush()
    }

    static void sayAndFinish(Socket socket, String text) {
        say(socket, text)
        socket.shutdownOutput()
    }
}
