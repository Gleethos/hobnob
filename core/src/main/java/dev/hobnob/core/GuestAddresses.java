package dev.hobnob.core;

import dev.hobnob.api.PeerId;

import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;

/// The local addresses that a host's listener sees guests come from.
interface GuestAddresses {

    /// The address for the guest that calls itself `guest`.
    InetAddress of(PeerId guest);

    /// All guests come from `127.0.0.1`.
    static GuestAddresses allTheSame() { return _ -> ipv4(127, 0, 0, 1); }

    /// Each guest gets an address of its own, `127.1.0.1`, `127.1.0.2` and so on, and keeps it when it comes
    /// again. After 4096 guests, the one that has not come for the longest time is forgotten.
    static GuestAddresses oneEach() { return new OneEach(); }

    final class OneEach implements GuestAddresses {

        private static final int MOST_GUESTS = 4096;
        private static final int LAST_NUMBER = 0xffff;

        // In the order in which the guests came last.
        private final LinkedHashMap<PeerId, Integer> numbers = new LinkedHashMap<>(16, 0.75f, true);
        private int last = 0;

        @Override public synchronized InetAddress of(PeerId guest) {
            Integer known = numbers.get(guest);
            int number = known != null ? known : nextFreeNumber();
            if (known == null) {
                if (numbers.size() == MOST_GUESTS) numbers.pollFirstEntry();
                numbers.put(guest, number);
            }
            return ipv4(127, 1, number >>> 8, number & 0xff);
        }

        private int nextFreeNumber() {
            do last = last == LAST_NUMBER ? 1 : last + 1;
            while (numbers.containsValue(last));
            return last;
        }
    }

    private static InetAddress ipv4(int... bytes) {
        try {
            return InetAddress.getByAddress(new byte[]{(byte) bytes[0], (byte) bytes[1], (byte) bytes[2], (byte) bytes[3]});
        } catch (UnknownHostException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }
}
