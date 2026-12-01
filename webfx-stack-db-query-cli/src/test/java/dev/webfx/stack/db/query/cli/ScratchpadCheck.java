package dev.webfx.stack.db.query.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * That the window's saved statements are kept the way something holding personal data must be.
 *
 * <p>The pad holds statements as typed, which can carry a name, an address or a cart uuid, so the
 * interesting assertions here are not "it round-trips" but the ones about permissions, about clearing,
 * and about the file not being left half-written where another front end could read it.
 *
 * @author Claude Code
 */
public final class ScratchpadCheck {

    private static int pass, fail;

    public static void main(String[] args) throws Exception {
        Path conf = Files.createTempDirectory("kbs-scratchpad").resolve("conf");
        Scratchpad pad = new Scratchpad(conf);

        section("Nothing yet");
        check("an absent pad loads as nothing", pad.load() == null);
        check("and does not create a file", !Files.exists(pad.file()));

        section("What was left there comes back");
        String two = "select name from Organization limit 20\n\nselect firstName from Person\n";
        pad.save(two);
        check("the directory was created", Files.isDirectory(conf));
        check("exactly what was written", two.equals(pad.load()));
        check("including the blank line that separates the statements",
              pad.load().contains("\n\n"));

        section("Owner-only, like the session cache beside it");
        PosixFileAttributeView view = Files.getFileAttributeView(pad.file(), PosixFileAttributeView.class);
        Set<PosixFilePermission> mode = view.readAttributes().permissions();
        check("the owner can read and write", mode.contains(PosixFilePermission.OWNER_READ)
                                              && mode.contains(PosixFilePermission.OWNER_WRITE));
        check("the group cannot read", !mode.contains(PosixFilePermission.GROUP_READ));
        check("others cannot read", !mode.contains(PosixFilePermission.OTHERS_READ));
        check("and nobody can execute it", !mode.contains(PosixFilePermission.OWNER_EXECUTE));

        section("Clearing it clears the FILE, not just the text");
        // Somebody who selects all and deletes has said what they want. A pad that kept the previous
        // contents would be keeping exactly the text they had just decided to be rid of.
        pad.save("");
        check("the file is gone", !Files.exists(pad.file()));
        check("and it loads as nothing", pad.load() == null);
        pad.save(two);
        pad.save("   \n  \n");
        check("whitespace counts as empty too", !Files.exists(pad.file()));

        section("A runaway paste cannot fill a disk");
        pad.save("x".repeat(250_000));
        check("kept, but capped", pad.load().length() == 100_000);

        section("Nothing is left half-written");
        pad.save(two);
        try (var entries = Files.list(conf)) {
            check("no temporary file survives a save",
                  entries.noneMatch(f -> f.getFileName().toString().contains(".writing.")));
        }

        section("Saving twice in a row is not a problem");
        pad.save("select 1 from A");
        pad.save("select 2 from B");
        check("the second wins", "select 2 from B".equals(pad.load()));

        System.out.println();
        System.out.println("ScratchpadCheck: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (ok) pass++; else fail++;
    }
}
