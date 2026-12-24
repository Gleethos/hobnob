package hobnob

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** A host app's own web server, which knows some pages. */
class WebServer implements AutoCloseable {

    private final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName('127.0.0.1'), 0), 0)
    private final Map<String, String> pages

    /** Each request, such as `POST /soup: More salt`, in their order. */
    final List<String> requests = new CopyOnWriteArrayList<>()

    /** The names of the headers of all requests. */
    final Set<String> headers = new CopyOnWriteArraySet<>()

    /** @param pages what to answer for each path */
    WebServer(Map<String, String> pages) {
        this.pages = pages
        server.executor = Executors.newVirtualThreadPerTaskExecutor()
        server.createContext('/') { HttpExchange exchange -> answer(exchange) }
        server.start()
    }

    InetSocketAddress getAddress() { server.address }

    private void answer(HttpExchange exchange) {
        headers.addAll(exchange.requestHeaders.keySet())
        var body = new String(exchange.requestBody.readAllBytes(), 'UTF-8')
        requests << "${exchange.requestMethod} ${exchange.requestURI}${body ? ": $body" : ''}".toString()
        var page = pages[exchange.requestURI.path]
        var bytes = (page ?: 'There is no such page').getBytes('UTF-8')
        exchange.sendResponseHeaders(page ? 200 : 404, bytes.length)
        exchange.responseBody.write(bytes)
        exchange.close()
    }

    @Override void close() { server.stop(0) }
}
