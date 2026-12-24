package hobnob

import java.util.concurrent.CopyOnWriteArrayList

/** A host app's own server: takes sockets on this device, and has each of them served on a thread of its own. */
class TcpServer implements AutoCloseable {

    private final ServerSocket listener = new ServerSocket(0, 50, InetAddress.getByName('127.0.0.1'))
    private final List<Socket> sockets = new CopyOnWriteArrayList<>()
    private final Closure<?> serve

    /** The addresses that the sockets came from, in their order. */
    final List<String> callers = new CopyOnWriteArrayList<>()

    /** @param serve gets each socket, which is closed afterwards */
    TcpServer(Closure<?> serve) {
        this.serve = serve
        Thread.ofVirtual().start(this::acceptAll)
    }

    /** Sends back in uppercase what a guest said, once the guest has finished. */
    static TcpServer shouting() {
        new TcpServer({ Socket socket ->
            var said = new String(socket.inputStream.readAllBytes(), 'UTF-8')
            socket.outputStream.write(said.toUpperCase(Locale.ROOT).getBytes('UTF-8'))
        })
    }

    /** Keeps every socket open, and says nothing. */
    static TcpServer silent() { new TcpServer({ Socket socket -> socket.inputStream.readAllBytes() }) }

    InetSocketAddress getAddress() { listener.localSocketAddress as InetSocketAddress }

    private void acceptAll() {
        while (!listener.closed) {
            Socket socket
            try { socket = listener.accept() } catch (IOException ignored) { return }
            sockets << socket
            callers << socket.inetAddress.hostAddress
            Thread.ofVirtual().start {
                try { socket.withCloseable { serve(it) } } catch (IOException ignored) { /* The guest left. */ }
            }
        }
    }

    @Override void close() {
        listener.close()
        sockets*.close()
    }
}
