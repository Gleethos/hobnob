package hobnob

import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobSettings

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays the program for the slow way, together with the network behind it, so that nothing leaves this device. An app
 * tells Hobnob the path of that program. The path here is one of a small shell script, which says that it takes its commands at a
 * port of this object. The object answers them as the real program does (Tor's "control-spec" and RFC 1928), as far
 * as Hobnob needs it, and brings guests to the one host that it knows.
 */
class StandInProgram implements AutoCloseable {

    /** The path to give to Hobnob. */
    final Path path

    /** Whether the program says that it is connected to its network. */
    volatile boolean isOnline = true

    /** Whether the program announces a host in its network, so that others can find it, once it is connected. */
    volatile boolean isAnnouncing = true

    /** Whether the route that the program takes when nobody asks for another one leads to somebody who does not answer. */
    volatile boolean isUsualRouteStuck = false

    /** Where the program found the host the last time. As the real one, it goes on looking there until it is told to forget it. */
    private volatile InetSocketAddress remembered = null

    /** How far a program has got with connecting to its network, in percent, given the how manieth one it is. */
    volatile Closure<Integer> progress = { int number -> isOnline ? 100 : 5 }

    /** How many programs have run so far. */
    final AtomicInteger started = new AtomicInteger()

    /** What happens to each socket that Hobnob opens to get to a host. */
    volatile Closure<?> serveGuest = { Socket guest -> leadToHost(guest) }

    private final HobnobPeerId host
    private final TcpServer commands = new TcpServer({ Socket socket -> takeCommands(socket) })
    private final TcpServer entry = new TcpServer({ Socket socket -> serveGuest(socket) })

    /** Where the programs that let guests in bring them, one for each that runs. */
    final Set<InetSocketAddress> waysIn = ConcurrentHashMap.newKeySet()

    /** The sockets on which guests were brought to hosts. They end with the program of the host. */
    private final Map<Socket, InetSocketAddress> led = new ConcurrentHashMap<>()

    /**
     * @param host the one peer that can be found, once it hosts with this program
     * @param then what the script does once it takes commands
     */
    StandInProgram(Path directory, HobnobPeerId host, String then = '') {
        this.host = host
        this.path = script(directory, takesCommandsAt(commands.address.port) + '\n' + then)
    }

    /** The settings of a peer on the internet that gets nowhere on the fast way, and has this program for the slow one. */
    HobnobSettings settingsFor(HobnobPeerSecret secret, HobnobProtocol protocol) {
        HobnobSettings.of(secret, protocol)
                .withNetwork(HobnobNetwork.internet().with(Obstacle.FAST_WAY_BLOCKED))
                .withPatience(new HobnobPatience(Duration.ofMillis(200), Duration.ofSeconds(20)))
                .withSlowWayProgram(path)
    }

    /** Writes a program that does `what`, and then runs until somebody ends it, or until this Java is gone. */
    static Path script(Path directory, String what) {
        var program = directory.resolve("program-${UUID.randomUUID()}")
        Files.writeString(program, """#!/bin/sh
while [ \$# -gt 0 ]; do
  case "\$1" in
    --DataDirectory) directory=\$2 ;;
    --ControlPortWriteToFile) note=\$2 ;;
  esac
  shift
done
$what
read -r end
""")
        return Files.setPosixFilePermissions(program, PosixFilePermissions.fromString('rwx------'))
    }

    /** What a script does to say that it takes commands at `port`. */
    static String takesCommandsAt(Object port) { "printf %032d 0 > \"\$directory/control_auth_cookie\"; echo PORT=127.0.0.1:$port > \"\$note\"" }

    /** The programs with the path `program` that this Java started and that run now. */
    static List<ProcessHandle> running(Path program) {
        ProcessHandle.current().children().filter { it.alive && it.info().arguments().orElse(new String[0]).contains(program.toString()) }.toList()
    }

    List<ProcessHandle> running() { running(path) }

    private void takeCommands(Socket socket) {
        var number = started.incrementAndGet()
        InetSocketAddress wayIn = null
        try {
            socket.inputStream.eachLine('US-ASCII') { command ->
                if (command.startsWith('ADD_ONION')) {
                    var port = (command =~ /Port=80,127\.0\.0\.1:(\d+)/)[0][1] as int
                    wayIn = new InetSocketAddress('127.0.0.1', port)
                }
                if (command == 'SIGNAL NEWNYM') remembered = null
                if (command.startsWith('DEL_ONION')) waysIn.remove(wayIn)
                if (command == 'GETINFO status/circuit-established' && isAnnouncing && progress(number) == 100 && waysIn.add(wayIn)) {
                    HobnobSpecification.say(socket, "650 HS_DESC UPLOADED ${addressOf(host)} UNKNOWN \$${'0' * 40}~somebody\r\n")
                }
                HobnobSpecification.say(socket, answerTo(command, number) + '250 OK\r\n')
            }
        } finally {
            if (wayIn != null) {
                waysIn.remove(wayIn)
                led.findAll { it.value == wayIn }.keySet()*.close()
            }
        }
    }

    private String answerTo(String command, int number) {
        switch (command) {
            case 'GETINFO net/listeners/socks': return "250-net/listeners/socks=\"127.0.0.1:${entry.address.port}\"\r\n"
            case 'GETINFO status/circuit-established': return "250-status/circuit-established=${progress(number) == 100 ? 1 : 0}\r\n"
            case 'GETINFO status/bootstrap-phase': return "250-status/bootstrap-phase=NOTICE BOOTSTRAP PROGRESS=${progress(number)} TAG=conn SUMMARY=\"Connecting\"\r\n"
            case ~/ADD_ONION.*/: return "250-ServiceID=${addressOf(host)}\r\n"
            default: return ''
        }
    }

    /** @param answer what the program says when it has found the host, which ends with an address and a port */
    void leadToHost(Socket guest, List<Integer> answer = [5, 0, 0, 1, 0, 0, 0, 0, 0, 0]) {
        var input = new DataInputStream(guest.inputStream)
        if (login(input, guest.outputStream).empty && isUsualRouteStuck) {
            sayNothing(input)
            return
        }
        input.readFully(new byte[4])
        var wanted = new String(input.readNBytes(input.read()), 'US-ASCII')
        input.readUnsignedShort()
        var wayIn = wanted == addressOf(host) + '.onion' ? remembered ?: waysIn.find() : null
        remembered = wayIn
        if (wayIn != null && !(wayIn in waysIn)) sayNothing(input)
        else if (wayIn == null) guest.outputStream.write([5, 4, 0, 1, 0, 0, 0, 0, 0, 0] as byte[])
        else new Socket(wayIn.address, wayIn.port).withCloseable { toHost ->
            led[toHost] = wayIn
            guest.outputStream.write(answer as byte[])
            var back = Thread.ofVirtual().start { passOn(toHost, guest) }
            passOn(guest, toHost)
            back.join()
            led.remove(toHost)
        }
    }

    /** Reads until Hobnob gives up. */
    private static void sayNothing(InputStream input) { while (input.read() >= 0); }

    /** The name that Hobnob says to get another route than the usual one, or nothing (RFC 1928, section 3, and RFC 1929). */
    private static String login(DataInputStream input, OutputStream output) {
        input.readUnsignedByte()
        var isAsked = input.readNBytes(input.readUnsignedByte()).contains(2 as byte)
        output.write([5, isAsked ? 2 : 0] as byte[])
        if (!isAsked) return ''
        input.readUnsignedByte()
        var name = new String(input.readNBytes(input.readUnsignedByte()), 'US-ASCII')
        input.readNBytes(input.readUnsignedByte())
        output.write([1, 0] as byte[])
        return name
    }

    /** As with the real program, both directions are over when one of them is. */
    private static void passOn(Socket from, Socket to) {
        try { from.inputStream.transferTo(to.outputStream) } catch (IOException ignored) { /* It is over. */ }
        from.close()
        to.close()
    }

    /** The name under which the network behind the real program finds `peer`. */
    private static String addressOf(HobnobPeerId peer) {
        byte[] version = [3]
        var digest = MessageDigest.getInstance('SHA3-256')
        digest.update('.onion checksum'.bytes)
        digest.update(peer.publicKey())
        byte[] checksum = digest.digest(version)
        var bits = [*peer.publicKey(), checksum[0], checksum[1], version[0]].collect { Integer.toBinaryString((it & 0xff) | 0x100).substring(1) }.join('')
        return (0..<56).collect { 'abcdefghijklmnopqrstuvwxyz234567'[Integer.parseInt(bits.substring(it * 5, it * 5 + 5), 2)] }.join('')
    }

    @Override void close() {
        commands.close()
        entry.close()
    }
}
