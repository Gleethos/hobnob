package dev.hobnob.core;

import java.time.Duration;

/// Until when something has to be done.
///
/// @param nanos    the time of [System#nanoTime()] then
/// @param whenLate what to say when it was not
record TorDeadline(long nanos, String whenLate) {

    static TorDeadline in(Duration time, String whenLate) { return new TorDeadline(System.nanoTime() + time.toNanos(), whenLate); }

    /// How long there is still, at least one millisecond, as none means forever to a socket.
    ///
    /// @throws TorProblem when it is over
    int millisLeft() throws TorProblem {
        long left = nanos - System.nanoTime();
        if (left <= 0) throw TorProblem.timedOut(whenLate);
        return (int) Math.min(Integer.MAX_VALUE, 1 + Duration.ofNanos(left).toMillis());
    }
}
