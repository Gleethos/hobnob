package dev.hobnob.core;

import dev.hobnob.api.HobnobPeerId;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/// A directory in which hosts on this device leave a note with their addresses, for one way in.
///
/// @param directory where the notes are
/// @param way       tells the notes for this way from those for others
record NoticeBoard(Path directory, String way) {

    private static final int MOST_BYTES = 4096;

    /// Puts up the note of `host`, until the result is closed.
    AutoCloseable put(HobnobPeerId host, List<String> addresses) throws IOException {
        Files.createDirectories(directory);
        Path note = noteOf(host);
        // Nobody reads half a note, as it is there at once.
        Path draft = Files.createTempFile(directory, "draft-", null);
        try {
            Files.write(draft, addresses);
            Files.move(draft, note, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(draft);
        }
        return () -> {
            // The same host may have started again and put up another one since.
            if (read(host).equals(addresses)) Files.deleteIfExists(note);
        };
    }

    /// The addresses in the note of `host`; none when there is no note, or something that is too large to be one.
    List<String> read(HobnobPeerId host) {
        try {
            Path note = noteOf(host);
            return Files.size(note) > MOST_BYTES ? List.of() : Files.readAllLines(note);
        } catch (IOException none) {
            return List.of();
        }
    }

    private Path noteOf(HobnobPeerId host) { return directory.resolve(host + "." + way); }
}
