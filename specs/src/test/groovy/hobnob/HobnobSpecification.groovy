package hobnob

import com.athaydes.spockframework.report.extension.SpockReportsSpecificationExtension
import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobReadiness
import dev.hobnob.api.HobnobSettings
import dev.hobnob.api.HobnobWay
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

    static final HobnobProtocol CHESS = HobnobProtocol.bytes('chess/1')
    static final HobnobProtocol RECIPES = HobnobProtocol.http('recipes/1')

    /** More than usual, so that a way that works is found also when other work slows this device down. */
    static final HobnobPatience PATIENT = new HobnobPatience(Duration.ofSeconds(20), Duration.ofSeconds(20))

    /** For a peer that gets nowhere on the fast way, but somewhere on the slow one. */
    static final HobnobPatience SOON_ON_THE_SLOW_WAY = new HobnobPatience(Duration.ofMillis(400), Duration.ofSeconds(20))

    /** For a peer that gets nowhere on either way. */
    static final HobnobPatience IMPATIENT = new HobnobPatience(Duration.ofMillis(400), Duration.ofMillis(400))

    @TempDir Path noticeBoard
    PollingConditions soon = new PollingConditions(timeout: 20, delay: 0.02)

    private final List<AutoCloseable> toClose = []

    /** All at the same time, as each peer may take a second to say goodbye. */
    def cleanup() { toClose.parallelStream().forEach { it.close() } }

    /** Says `text` once for a table of examples. The report would otherwise repeat it for each of them. */
    void reportInfo(Object text) {
        var isFirstExample = specificationContext.currentIteration.iterationIndex == 0
        if (isFirstExample || specificationContext.currentFeature.reportIterations) SpockReportsSpecificationExtension.reportInfo(this, text)
    }

    /** Has `resource` closed after the scenario. */
    def <T extends AutoCloseable> T closedLater(T resource) {
        toClose << resource
        return resource
    }

    HobnobNetwork getThisDevice() { HobnobNetwork.onThisDevice(noticeBoard) }

    /** Opens the peer with this `secret`. */
    Hobnob open(HobnobPeerSecret secret, HobnobProtocol protocol, HobnobNetwork network = thisDevice, HobnobPatience patience = PATIENT) {
        open(HobnobSettings.of(secret, protocol).withNetwork(network).withPatience(patience))
    }

    Hobnob open(HobnobSettings settings) { closedLater(HobnobCore.open(settings)) }

    /** Tells `peer` to host, and waits until guests get in on each of `ways`. */
    void startHosting(Hobnob peer, HobnobListeners listeners, List<HobnobWay> ways = HobnobWay.values()) {
        peer.tell(new HobnobCommand.StartHosting(listeners))
        soon.eventually {
            var hosting = peer.state().hosting() as HobnobHosting.On
            assert !(HobnobWay.FAST in ways) || hosting.fastWay() == new HobnobReadiness.Ready()
            assert !(HobnobWay.SLOW in ways) || hosting.slowWay() == new HobnobReadiness.Ready()
        }
    }

    /** Tells `guest` to connect to `host`, and waits for how that ends. */
    HobnobConnection connect(Hobnob guest, HobnobPeerId host) {
        guest.tell(new HobnobCommand.Connect(host))
        return outcome(guest, host)
    }

    /** How the attempt of `guest` to reach `host` ended, once it did. */
    HobnobConnection outcome(Hobnob guest, HobnobPeerId host) {
        soon.eventually { assert !(guest.state().connectionTo(host).get() instanceof HobnobConnection.Connecting) }
        return guest.state().connectionTo(host).get()
    }

    /** Opens a socket through `door`, past its password. */
    Socket enter(HobnobDoor.Bytes door) {
        var socket = closedLater(new Socket(door.address().address, door.address().port))
        socket.soTimeout = 10_000
        socket.outputStream.write(door.greeting())
        return socket
    }

    /** What comes out of `socket` until the other side sends no more. */
    static String readAll(Socket socket) { new String(socket.inputStream.readAllBytes(), 'UTF-8') }

    /** What comes out of `socket` until it ends, also when it is cut off. */
    static String readUntilItEnds(Socket socket) {
        var read = new StringBuilder()
        try {
            for (int next; (next = socket.inputStream.read()) >= 0; ) read.append(next as char)
        } catch (SocketTimeoutException ignored) {
            throw new AssertionError((Object) 'the socket is still open')
        } catch (IOException ignored) { /* It was cut off, which is an end too. */ }
        return read
    }

    static void say(Socket socket, String text) {
        socket.outputStream.write(text.getBytes('UTF-8'))
        socket.outputStream.flush()
    }

    static void sayAndFinish(Socket socket, String text) {
        say(socket, text)
        socket.shutdownOutput()
    }
}
