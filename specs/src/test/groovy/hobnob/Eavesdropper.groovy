package hobnob

import dev.hobnob.api.HobnobPeerId

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Somebody between two devices who passes on every packet, and keeps a copy of all of them. */
class Eavesdropper implements AutoCloseable {

    private static final InetAddress HERE = InetAddress.getByName('127.0.0.1')

    private final List<DatagramSocket> sockets = Collections.synchronizedList([])
    private final ByteArrayOutputStream seen = new ByteArrayOutputStream()

    /** Changes the notes of `host` on `noticeBoard`, so that they lead here. */
    void getInBetween(Path noticeBoard, HobnobPeerId host) {
        Files.list(noticeBoard).withCloseable { files -> files.filter { it.fileName.toString().startsWith(host.text()) }.toList() }.each { note ->
            int hostPort = Files.readString(note).findAll(/127\.0\.0\.1:(\d+)/) { it[1] as int }.first()
            Files.writeString(note, "127.0.0.1:${listenFor(hostPort)}\n")
        }
    }

    private int listenFor(int hostPort) {
        var entry = newSocket()
        // For each guest a socket of its own, so that the answers of the host find their way back.
        var towardsHost = new ConcurrentHashMap<SocketAddress, DatagramSocket>()
        passOn(entry) { DatagramPacket packet ->
            var guest = packet.socketAddress
            var exit = towardsHost.computeIfAbsent(guest) {
                var socket = newSocket()
                passOn(socket) { DatagramPacket answer -> entry.send(new DatagramPacket(answer.data, answer.length, guest)) }
                return socket
            }
            exit.send(new DatagramPacket(packet.data, packet.length, HERE, hostPort))
        }
        return entry.localPort
    }

    private DatagramSocket newSocket() {
        var socket = new DatagramSocket(0, HERE)
        sockets << socket
        return socket
    }

    private void passOn(DatagramSocket from, Closure<?> how) {
        Thread.ofVirtual().start {
            try {
                while (true) {
                    var packet = new DatagramPacket(new byte[65_536], 65_536)
                    from.receive(packet)
                    synchronized (seen) { seen.write(packet.data, 0, packet.length) }
                    how(packet)
                }
            } catch (IOException ignored) { /* It was closed. */ }
        }
    }

    int bytesSeen() { synchronized (seen) { seen.size() } }

    boolean hasSeen(String text) { synchronized (seen) { seen.toString('ISO-8859-1').contains(text) } }

    @Override void close() { sockets*.close() }
}
