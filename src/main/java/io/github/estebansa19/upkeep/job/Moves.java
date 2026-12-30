package io.github.estebansa19.upkeep.job;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/** Renames that survive Windows, where they fail while an antivirus, indexer or backup has the file open for a moment. */
public final class Moves {
    private static final int TRIES = 100, PAUSE = 50;

    private Moves() {}

    public static void move(Path from, Path to, CopyOption... options) throws IOException {
        for (int tries = 1; ; tries++) {
            try {
                Files.move(from, to, options);
                return;
            } catch (NoSuchFileException | FileAlreadyExistsException e) {
                throw e;
            } catch (FileSystemException e) {
                if (tries == TRIES) throw e;
                pause();
            }
        }
    }

    private static void pause() throws IOException {
        try {
            Thread.sleep(PAUSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }
}
