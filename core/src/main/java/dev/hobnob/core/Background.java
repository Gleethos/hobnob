package dev.hobnob.core;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The threads of one Hobnob, so that closing it can wait for what is still going on.
///
/// They are virtual threads. This is the one place to change for a Java without those, such as Android's.
final class Background {

    private final Set<Thread> running = ConcurrentHashMap.newKeySet();

    Thread start(String name, Runnable task) {
        Thread thread = Thread.ofVirtual().name("hobnob-" + name).unstarted(() -> {
            try {
                task.run();
            } finally {
                running.remove(Thread.currentThread());
            }
        });
        running.add(thread);
        thread.start();
        return thread;
    }

    /// Waits until every thread ended, but not longer than `atMost`. The thread that calls this keeps
    /// its interruption for later, as what it waits for is the clean-up.
    void awaitEnd(Duration atMost) {
        long deadline = System.nanoTime() + atMost.toNanos();
        // One thread may have started another in the meantime.
        while (deadline - System.nanoTime() > 0) {
            var others = running.stream().filter(thread -> !thread.equals(Thread.currentThread())).toList();
            if (others.isEmpty()) return;
            for (Thread thread : others) awaitEnd(thread, Duration.ofNanos(deadline - System.nanoTime()));
        }
    }

    static void awaitEnd(Thread thread, Duration atMost) {
        long deadline = System.nanoTime() + atMost.toNanos();
        boolean interrupted = false;
        for (long left = atMost.toNanos(); left > 0; left = deadline - System.nanoTime()) {
            try {
                if (thread.join(Duration.ofNanos(left))) break;
            } catch (InterruptedException later) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
