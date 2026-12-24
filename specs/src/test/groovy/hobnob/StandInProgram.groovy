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

    /** What happens to each socket that Hobnob opens to get to a host. */
    volatile Closure<?> serveGuest = { Socket guest -> leadToHost(guest) }

    private final HobnobPeerId host
    private final TcpServer commands = new TcpServer({ Socket socket -> takeCommands(socket) })
    private final TcpServer entry = new TcpServer({ Socket socket -> serveGuest(socket) })

    /** Where the programs that let guests in bring them, one for each that runs. */
    final Set<InetSocketAddress> waysIn = ConcurrentHashMap.newKeySet()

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
        InetSocketAddress wayIn = null
        try {
            socket.inputStream.eachLine('US-ASCII') { command ->
                if (command.startsWith('ADD_ONION')) {
                    var port = (command =~ /Port=80,127\.0\.0\.1:(\d+)/)[0][1] as int
                    waysIn << (wayIn = new InetSocketAddress('127.0.0.1', port))
                }
                HobnobSpecification.say(socket, answerTo(command) + '250 OK\r\n')
            }
        } finally {
            if (wayIn != null) waysIn.remove(wayIn)
        }
    }

    private String answerTo(String command) {
        switch (command) {
            case 'GETINFO net/listeners/socks': return "250-net/listeners/socks=\"127.0.0.1:${entry.address.port}\"\r\n"
            case 'GETINFO status/circuit-established': return "250-status/circuit-established=${isOnline ? 1 : 0}\r\n"
            case ~/ADD_ONION.*/: return "250-ServiceID=${addressOf(host)}\r\n"
            default: return ''
        }
    }

    /** @param answer what the program says when it has found the host, which ends with an address and a port */
    void leadToHost(Socket guest, List<Integer> answer = [5, 0, 0, 1, 0, 0, 0, 0, 0, 0]) {
        var input = new DataInputStream(guest.inputStream)
        input.readFully(new byte[3])
        guest.outputStream.write([5, 0] as byte[])
        input.readFully(new byte[4])
        var wanted = new String(input.readNBytes(input.read()), 'US-ASCII')
        input.readUnsignedShort()
        var wayIn = wanted == addressOf(host) + '.onion' ? waysIn.find() : null
        if (wayIn == null) guest.outputStream.write([5, 4, 0, 1, 0, 0, 0, 0, 0, 0] as byte[])
        else new Socket(wayIn.address, wayIn.port).withCloseable { toHost ->
            guest.outputStream.write(answer as byte[])
            var back = Thread.ofVirtual().start { passOn(toHost, guest) }
            passOn(guest, toHost)
            back.join()
        }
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
