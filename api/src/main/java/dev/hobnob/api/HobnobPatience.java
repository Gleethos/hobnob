package dev.hobnob.api;

import java.time.Duration;

/// How long Hobnob tries a way to a host before it gives up on it.
///
/// @param fastWay how long to wait for an answer on the fast way, before trying the slow one. Getting ready to ask may take as long again in a slow
///                network, but usually takes a moment
/// @param slowWay how long to wait for an answer on the slow way, before the host is [HobnobConnection.Unreachable].
///                Starting the slow way takes up to 7 seconds more
/// @throws IllegalArgumentException when one of them is not more than zero, or is more than a day
public record HobnobPatience(Duration fastWay, Duration slowWay) {

    /// 3 seconds for the fast way, which answers within one if it works at all, and 45 for the slow one.
    public static final HobnobPatience DEFAULT = new HobnobPatience(Duration.ofSeconds(3), Duration.ofSeconds(45));

    public HobnobPatience {
        requireReasonable(fastWay);
        requireReasonable(slowWay);
    }

    private static void requireReasonable(Duration time) {
        if (!time.isPositive() || time.compareTo(Duration.ofDays(1)) > 0)
            throw new IllegalArgumentException("not between zero and a day: " + time);
    }
}
