package dev.hobnob.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The connection over which a Tor program takes commands. The program ends when it is closed, once it was
/// told to with [#takeOwnership]. Several threads can ask at the same time.
final class TorControl implements AutoCloseable {

    private static final int MOST_BYTES_IN_LINE = 1024;
    private static final int MILLIS_BETWEEN_CHECKS = 100;
    private static final Pattern SOCKS_LISTENER = Pattern.compile("250-net/listeners/socks=\"127\\.0\\.0\\.1:([0-9]{1,5})\"");
    private static final Pattern PROGRESS = Pattern.compile("250-status/bootstrap-phase=.* PROGRESS=([0-9]{1,3}) .*");
    private static final Pattern SERVICE_ID = Pattern.compile("250-ServiceID=([a-z2-7]{56})");

    private static final String NEWS = "650 ";
    private static final String ANNOUNCED = NEWS + "HS_DESC UPLOADED ";

    private final Socket socket;
    private volatile boolean isAnnounced = false;

    TorControl(InetSocketAddress address, TorDeadline deadline) throws IOException {
        socket = new Socket(Proxy.NO_PROXY);
        try {
            socket.connect(address, deadline.millisLeft());
        } catch (IOException failed) {
            socket.close();
            throw failed;
        }
    }

    /// Proves with the content of a file that only this user can read that the commands come from this user.
    void authenticate(byte[] cookie, TorDeadline deadline) throws IOException, InterruptedException {
        byte[] hex = HexFormat.of().formatHex(cookie).getBytes(StandardCharsets.US_ASCII);
        try {
            send("AUTHENTICATE ", hex, "");
        } finally {
            Arrays.fill(hex, (byte) 0);
        }
        requireOk(deadline);
    }

    /// Has the program end when this connection does, also when this Java ends without a goodbye.
    void takeOwnership(TorDeadline deadline) throws IOException, InterruptedException {
        send("TAKEOWNERSHIP");
        requireOk(deadline);
    }

    /// The local port at which the program takes connections to other peers.
    synchronized int socksPort(TorDeadline deadline) throws IOException, InterruptedException {
        send("GETINFO net/listeners/socks");
        Matcher answer = SOCKS_LISTENER.matcher(readLine(deadline));
        requireOk(deadline);
        if (!answer.matches()) throw TorProblem.failed("Tor did not report a single IPv4 loopback SOCKS listener");
        return Integer.parseInt(answer.group(1));
    }

    /// Whether the program has a connection through its network. After the device went offline, this may
    /// still be true for minutes.
    synchronized boolean isConnected(TorDeadline deadline) throws IOException, InterruptedException {
        send("GETINFO status/circuit-established");
        String answer = readLine(deadline);
        requireOk(deadline);
        return answer.equals("250-status/circuit-established=1");
    }

    /// How far the program has got with connecting to its network, in percent. It stays at 100 when it goes offline later.
    synchronized int progress(TorDeadline deadline) throws IOException, InterruptedException {
        send("GETINFO status/bootstrap-phase");
        Matcher answer = PROGRESS.matcher(readLine(deadline));
        requireOk(deadline);
        if (!answer.matches()) throw TorProblem.failed("Tor did not report its progress");
        return Integer.parseInt(answer.group(1));
    }

    /// Has the program tell when it has announced a host, from now on. It does so together with its next answer.
    synchronized void askForNews(TorDeadline deadline) throws IOException, InterruptedException {
        send("SETEVENTS HS_DESC");
        requireOk(deadline);
    }

    /// Whether others can find the host of [#addOnion]. Before, they learn that there is none, or where one with the same key was earlier.
    boolean isAnnounced() { return isAnnounced; }

    /// Has the relays that lead guests here know that this host is gone. Otherwise they would go on for a while to tell guests that it is on
    /// its way to them.
    synchronized void removeOnion(OnionAddress address, TorDeadline deadline) throws IOException, InterruptedException {
        send("DEL_ONION " + address.name());
        requireOk(deadline);
    }

    /// Has the program forget where it found hosts, and which relays it used. What is connected stays connected.
    synchronized void forgetHosts(TorDeadline deadline) throws IOException, InterruptedException {
        send("SIGNAL NEWNYM");
        requireOk(deadline);
    }

    /// Lets others reach `listener` under the onion address of `key`, until this is closed.
    ///
    /// @param key in Tor's way of writing it
    synchronized OnionAddress addOnion(byte[] key, InetSocketAddress listener, TorDeadline deadline) throws IOException, InterruptedException {
        String target = listener.getAddress().getHostAddress() + ":" + listener.getPort();
        send("ADD_ONION ED25519-V3:", key, " Flags=DiscardPK Port=" + TorSocks.PORT + "," + target);
        Matcher answer = SERVICE_ID.matcher(readLine(deadline));
        if (!answer.matches()) throw TorProblem.failed("Tor refused to add the onion service");
        requireOk(deadline);
        return new OnionAddress(answer.group(1));
    }

    private void send(String command) throws IOException { send(command, new byte[0], ""); }

    /// The secret is not a text, so that it can be wiped after this.
    private void send(String before, byte[] secret, String after) throws IOException {
        var output = socket.getOutputStream();
        output.write(before.getBytes(StandardCharsets.US_ASCII));
        output.write(secret);
        output.write((after + "\r\n").getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    private void requireOk(TorDeadline deadline) throws IOException, InterruptedException {
        if (!readLine(deadline).equals("250 OK")) throw TorProblem.failed("Tor refused a control command");
    }

    /// The next line of an answer. News may come in between.
    private String readLine(TorDeadline deadline) throws IOException, InterruptedException {
        while (true) {
            String line = readAnyLine(deadline);
            if (!line.startsWith(NEWS)) return line;
            if (line.startsWith(ANNOUNCED)) isAnnounced = true;
        }
    }

    private String readAnyLine(TorDeadline deadline) throws IOException, InterruptedException {
        var input = socket.getInputStream();
        var line = new ByteArrayOutputStream();
        while (line.size() <= MOST_BYTES_IN_LINE) {
            // A read does not notice an interruption, so it never lasts long.
            if (Thread.interrupted()) throw new InterruptedException();
            socket.setSoTimeout(Math.min(MILLIS_BETWEEN_CHECKS, deadline.millisLeft()));
            int next;
            try {
                next = input.read();
            } catch (SocketTimeoutException nothingYet) {
                continue;
            }
            if (next < 0) throw TorProblem.failed("Tor closed its control connection");
            if (next == '\n') return line.toString(StandardCharsets.US_ASCII).stripTrailing();
            line.write(next);
        }
        throw TorProblem.failed("Tor sent a control reply that is too long");
    }

    @Override public void close() { Closing.quietly(socket); }
}
