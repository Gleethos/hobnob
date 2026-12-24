package dev.hobnob.core;

import dev.hobnob.api.HobnobTrouble;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The program that an app brings along for the slow way: where it is, and how to start it.
///
/// @param executable the program; empty when the app has none
/// @param isOnline   whether it can use the network
record TorProgram(Optional<Path> executable, boolean isOnline) {

    private static final Duration TIME_TO_START = Duration.ofSeconds(5);
    private static final Duration TIME_TO_STOP = Duration.ofSeconds(2);
    private static final Pattern CONTROL_PORT = Pattern.compile("PORT=127\\.0\\.0\\.1:([0-9]{1,5})");
    private static final int COOKIE_BYTES = 32;

    /// What a started program is for.
    enum Task {
        /// Taking connections to other peers, on a local port that the program chooses.
        CONNECT("127.0.0.1:auto OnionTrafficOnly"),
        /// Letting guests in.
        HOST("0");

        private final String socksPort;

        Task(String socksPort) { this.socksPort = socksPort; }
    }

    /// Whether the app has one, for all that it says.
    boolean isThere() { return executable.isPresent(); }

    /// The program, as a path that can be started.
    ///
    /// @throws TorProblem when there is none
    Path requireExecutable() throws TorProblem {
        Path program = executable.orElseThrow(() -> unavailable("there is no program for it"));
        if (!program.isAbsolute()) throw unavailable("the path of the Tor program has to be an absolute one: " + program);
        if (!Files.isRegularFile(program)) throw unavailable("there is no Tor program at " + program);
        if (!Files.isExecutable(program)) throw unavailable("the Tor program is not executable: " + program);
        return program;
    }

    private static TorProblem unavailable(String details) { return new TorProblem(HobnobTrouble.Kind.UNAVAILABLE, details); }

    /// Starts the program, with a new empty directory for what it writes, and waits until it takes commands.
    Running start(Task task) throws IOException, InterruptedException {
        Path program = requireExecutable();
        var deadline = TorDeadline.in(TIME_TO_START, "Tor startup timed out");
        Path directory = Files.createTempDirectory("hobnob-tor-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Process process = null;
        TorControl control = null;
        try {
            process = launch(program, task, directory);
            Path cookieFile = directory.resolve("control_auth_cookie");
            control = new TorControl(awaitControlAddress(process, directory.resolve("control"), cookieFile, deadline), deadline);
            control.authenticate(Files.readAllBytes(cookieFile), deadline);
            control.takeOwnership(deadline);
            return new Running(process, control, directory);
        } catch (IOException | InterruptedException | RuntimeException failed) {
            if (control != null) control.close();
            if (process != null) stop(process);
            delete(directory);
            throw failed;
        }
    }

    private Process launch(Path program, Task task, Path directory) throws IOException {
        // An empty configuration, so that the one of a Tor that is installed on this device has no say.
        Path empty = Files.createFile(directory.resolve("torrc"));
        var builder = new ProcessBuilder(program.toString(), "--defaults-torrc", empty.toString(),
                "-f", empty.toString(), "--DataDirectory", directory.toString(), "--DisableNetwork", "0",
                "--SocksPort", task.socksPort, "--ControlPort", "127.0.0.1:auto",
                "--ControlPortWriteToFile", directory.resolve("control").toString(), "--CookieAuthentication", "1",
                "--__OwningControllerProcess", Long.toString(ProcessHandle.current().pid()));
        // With this, the program sends everything to a local port at which nobody listens.
        if (!isOnline) builder.command().addAll(List.of("--Socks5Proxy", "127.0.0.1:9"));
        // The Tor Project's bundle has the program's libraries next to it.
        builder.environment().merge("LD_LIBRARY_PATH", String.valueOf(program.getParent()), (others, own) -> own + ":" + others);
        return builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static InetSocketAddress awaitControlAddress(Process process, Path addressFile, Path cookieFile, TorDeadline deadline)
            throws IOException, InterruptedException {
        while (true) {
            if (!process.isAlive()) throw TorProblem.failed("Tor daemon exited");
            if (Files.exists(addressFile) && Files.exists(cookieFile) && Files.size(cookieFile) == COOKIE_BYTES) {
                Matcher address = CONTROL_PORT.matcher(Files.readString(addressFile).strip());
                if (address.matches())
                    return new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), Integer.parseInt(address.group(1)));
            }
            Thread.sleep(Math.min(25, deadline.millisLeft()));
        }
    }

    /// Asks the program to end, and ends it when it does not. An interruption is kept for later.
    private static void stop(Process process) {
        boolean interrupted = false;
        for (Runnable way : List.<Runnable>of(process::destroy, process::destroyForcibly)) {
            way.run();
            long deadline = System.nanoTime() + TIME_TO_STOP.toNanos();
            while (process.isAlive() && deadline - System.nanoTime() > 0) {
                try {
                    process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                } catch (InterruptedException later) {
                    interrupted = true;
                }
            }
            if (!process.isAlive()) break;
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static void delete(Path directory) {
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        } catch (IOException | java.io.UncheckedIOException leftBehind) {
            // It is in the directory for temporary files, and holds nothing that is worth anything now.
        }
    }

    /// A program that runs, and takes commands.
    static final class Running implements AutoCloseable {

        private static final Duration PAUSE_BETWEEN_CHECKS = Duration.ofSeconds(1);
        private static final Duration TIME_TO_ANSWER = Duration.ofSeconds(5);
        /// How long the first program may go without any progress.
        static final Duration PATIENCE_WITHOUT_PROGRESS = Duration.ofSeconds(30);
        private static final Duration MOST_PATIENCE = Duration.ofMinutes(5);

        private final Process process;
        private final TorControl control;
        private final Path directory;
        private final CompletableFuture<Long> connectedAt = new CompletableFuture<>();
        private volatile boolean isStuck = false;

        private Running(Process process, TorControl control, Path directory) {
            this.process = process;
            this.control = control;
            this.directory = directory;
        }

        Process process() { return process; }

        TorControl control() { return control; }

        /// Ends the program when it stops getting anywhere before it is connected. This waits until it is connected or has ended.
        ///
        /// Tor picks the relays through which it gets into its network at random, and stays with them. Once in a while it
        /// picks some that do not answer, and then waits for minutes, while a new one that picks others needs only some
        /// seconds. In a slow network it takes long too, but goes on step by step, and starting again would only make that longer.
        ///
        /// @param patience how long it may go without any progress
        void endWhenStuck(Duration patience) {
            try {
                int before = -1;
                long since = System.nanoTime();
                while (!process.waitFor(PAUSE_BETWEEN_CHECKS)) {
                    int now = control.progress(TorDeadline.in(TIME_TO_ANSWER, "Tor control reply timed out"));
                    if (now == 100) {
                        connectedAt.complete(System.nanoTime());
                        return;
                    }
                    if (now != before) since = System.nanoTime();
                    before = now;
                    if (System.nanoTime() - since >= patience.toNanos()) {
                        isStuck = true;
                        stop(process);
                    }
                }
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            } catch (IOException noAnswer) {
                // Whoever uses the program finds that out too.
            }
        }

        /// Whether the program has been connected to its network for at least `time`, as far as [#endWhenStuck] knows.
        boolean isConnectedFor(Duration time) { return connectedAt.isDone() && System.nanoTime() - connectedAt.join() >= time.toNanos(); }

        /// How long the program after one that had `patience` may go without any progress. In a very slow network even a single step may take
        /// longer than the first one had time for.
        static Duration moreThan(Duration patience) {
            Duration more = patience.multipliedBy(2);
            return more.compareTo(MOST_PATIENCE) < 0 ? more : MOST_PATIENCE;
        }

        /// Whether the program was ended by [#endWhenStuck].
        boolean isStuck() { return isStuck; }

        void requireAlive() throws TorProblem {
            if (!process.isAlive()) throw whyItEnded();
        }

        TorProblem whyItEnded() {
            return isStuck ? TorProblem.timedOut("Tor is not connected to its network") : TorProblem.failed("Tor daemon exited");
        }

        @Override public void close() {
            control.close();
            stop(process);
            delete(directory);
        }
    }
}
