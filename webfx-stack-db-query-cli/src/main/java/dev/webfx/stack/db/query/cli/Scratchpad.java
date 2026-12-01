package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * The statements left in the window's editor, kept so that closing it does not throw them away.
 *
 * <h3>It is as sensitive as the terminal's typed history, and treated the same</h3>
 *
 * <p>A statement is written down <b>as typed</b>, and what somebody types can be anything: {@code where
 * email = '…'}, a person's name in a filter, a cart uuid pasted into a parameter. So this is not a
 * preferences file. It lives in {@code conf/} at mode 600, is named in the repository's deny rules and in
 * the credential guard, and {@code scripts/kbs forget-history} deletes it along with the terminal's
 * history — because "forget what I typed" means all of it, and an operator should not have to know which
 * files exist.
 *
 * <p><b>Flagged rather than assumed harmless:</b> this is personal data stored OUTSIDE the database, which
 * neither {@code scripts/gdpr-anonymise} nor the erasure routines can reach. The deletion path ships with
 * it, which is the rule, and it is one command rather than a file somebody has to find.
 *
 * <h3>One pad, not one per server</h3>
 *
 * <p>The terminal keeps a history file per host, because a recalled line carries its own {@code --server}
 * and replaying a staging line against production is the mistake that shape prevents. A statement here
 * carries no server at all — the window's header does — so splitting the pad by host would divide
 * somebody's working notes for no safety gained.
 *
 * @author Claude Code
 */
public final class Scratchpad {

    public static final String FILE_NAME = "kbs-cli-scratchpad.dql";

    /** Enough for a page of working statements, and a limit so a runaway paste cannot fill a disk. */
    private static final int LIMIT = 100_000;

    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");

    private final Path file;

    public Scratchpad(Path confDirectory) {
        this.file = confDirectory.resolve(FILE_NAME);
    }

    public Path file() {
        return file;
    }

    /** What was last left there, or null when there is nothing — never an exception. */
    public String load() {
        try {
            if (!Files.exists(file))
                return null;
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.isBlank() ? null : text;
        } catch (IOException | RuntimeException e) {
            // A pad that cannot be read is an empty one. Refusing to open the window over it would be the
            // wrong trade, and the operator still has whatever they are about to type.
            return null;
        }
    }

    /**
     * Writes it down, owner-only, replacing what was there.
     *
     * <p>Blank clears the file rather than leaving the last version behind: somebody who selects all and
     * deletes has said what they want, and a pad that quietly kept the previous contents would be keeping
     * exactly the text they had just decided to get rid of.
     *
     * <p>Through a temporary file and an atomic move, with the mode set at CREATE time — same bargain as
     * the session cache: a create-then-chmod leaves a window in which the file is readable by others.
     */
    public void save(String text) throws IOException {
        if (text == null || text.isBlank()) {
            Files.deleteIfExists(file);
            return;
        }
        String kept = text.length() > LIMIT ? text.substring(0, LIMIT) : text;
        Files.createDirectories(file.getParent());
        Path pending = file.resolveSibling(FILE_NAME + ".writing." + ProcessHandle.current().pid());
        Files.deleteIfExists(pending);
        Files.createFile(pending, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        Files.writeString(pending, kept, StandardCharsets.UTF_8);
        Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
