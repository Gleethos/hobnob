package dev.hobnob.core;

import dev.hobnob.api.Hobnob;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// Who wants to hear that the state changed. Each is called on a thread of its own, so that a slow one
/// holds up nobody else.
final class Watchers {

    private final Set<Watcher> watchers = ConcurrentHashMap.newKeySet();

    Hobnob.Subscription add(Runnable whenChanged) {
        var watcher = new Watcher(whenChanged);
        watchers.add(watcher);
        return watcher;
    }

    void stateChanged() { watchers.forEach(Watcher::stateChanged); }

    private final class Watcher implements Hobnob.Subscription {

        private enum Calling { NOT, NOW, NOW_AND_AGAIN }

        private final Runnable whenChanged;
        private Calling calling = Calling.NOT;

        Watcher(Runnable whenChanged) { this.whenChanged = whenChanged; }

        synchronized void stateChanged() {
            if (calling == Calling.NOT) Thread.ofVirtual().name("hobnob-watcher").start(this::callUntilUpToDate);
            calling = calling == Calling.NOT ? Calling.NOW : Calling.NOW_AND_AGAIN;
        }

        private void callUntilUpToDate() {
            do {
                try {
                    if (watchers.contains(this)) whenChanged.run();
                } catch (RuntimeException | Error failed) {
                    Thread me = Thread.currentThread();
                    me.getUncaughtExceptionHandler().uncaughtException(me, failed);
                }
            } while (hasToCallAgain());
        }

        private synchronized boolean hasToCallAgain() {
            boolean again = calling == Calling.NOW_AND_AGAIN;
            calling = again ? Calling.NOW : Calling.NOT;
            return again;
        }

        @Override public void close() { watchers.remove(this); }
    }
}
