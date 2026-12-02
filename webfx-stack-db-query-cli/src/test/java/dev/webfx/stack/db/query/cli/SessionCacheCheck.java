package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That the one new secret this tool creates stays owner-only, short-lived, and out of every log line.
 *
 * <h3>Why each of these is a check and not a convention</h3>
 *
 * <ul>
 *   <li><b>Mode 600 on write</b> is easy to get right once and easy to lose: a later rewrite of the file
 *       through a different code path, or a create-then-chmod, leaves a window or a wrong mode behind.</li>
 *   <li><b>Mode 600 on READ</b> is the half that actually protects anything. A file created once with the
 *       wrong umask stays wrong for ever and nothing notices; refusing to present it is what makes the write
 *       side's correctness verifiable after the fact.</li>
 *   <li><b>Expiry</b> bounds how long a leaked file is worth stealing. Thirty minutes is the server's access
 *       window, so a cache older than that is already refused by the server — expiring it here turns an
 *       unexplained refusal into a sign-in prompt.</li>
 *   <li><b>Redaction</b> because the entry is the kind of object that ends up in a log line by accident, and
 *       the field it carries is a bearer credential.</li>
 * </ul>
 *
 * <p><b>Probed by deletion:</b> removing the permission check from {@code load}, the expiry comparison, and
 * the {@code toString} override each made this check fail; all three were restored.
 *
 * @author Claude Code
 */
public class SessionCacheCheck {

    static final long NOW = 1_700_000_000_000L;

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("read-scope-cli-check");
        directory.toFile().deleteOnExit();
        SessionCache cache = new SessionCache(directory);
        SessionCache.Entry entry = new SessionCache.Entry("a-token-shaped-string", "operator",
                                                          Audience.BACK_OFFICE, "wss://example:443", NOW);

        section("The file name is the tool's, never a caller's");
        check("the cache sits at conf/" + SessionCache.FILE_NAME,
              cache.file().equals(directory.resolve(SessionCache.FILE_NAME)));
        check("and the name is a constant the deny rules can match on",
              "read-scope-cli-session.properties".equals(SessionCache.FILE_NAME));

        section("Nothing cached is nothing presented");
        check("an absent cache reads as no session", cache.load(NOW) == null);

        section("A stored session comes back, and only to its owner");
        cache.store(entry);
        check("the file exists", Files.exists(cache.file()));
        check("it is mode 600", "rw-------".equals(modeOf(cache.file())));
        check("it has no permission problem", cache.permissionProblem() == null);
        SessionCache.Entry loaded = cache.load(NOW);
        check("the token comes back", loaded != null && entry.token().equals(loaded.token()));
        check("so do the caller, the audience and the server, which a run needs to refuse the wrong cache",
              loaded != null && "operator".equals(loaded.username())
              && loaded.audience() == Audience.BACK_OFFICE
              && "wss://example:443".equals(loaded.server()));

        section("A cache anyone else can read is refused, not used");
        setMode(cache.file(), "rw-r--r--");
        check("a group/world-readable cache is reported as a problem", cache.permissionProblem() != null);
        boolean refused = false;
        try {
            cache.load(NOW);
        } catch (IOException e) {
            refused = e.getMessage().contains("chmod 600");
        }
        check("and loading it throws, naming the fix", refused);
        check("the file is still there — deleting it would hide the misconfiguration", Files.exists(cache.file()));
        // WRITING IS REFUSED TOO, which it was not before slots existed. Then a store truncated the file and
        // wrote one session, so it could repair the mode on its way past and nothing was trusted. A store
        // now has to READ, to keep the other slots -- and a file the group or the world can write may hold
        // slots somebody else put there, so reading them back would adopt them and present them later as
        // this operator's own. Refusing is the smaller cost, and `signout` still works to throw the file
        // away because clearing deletes without reading.
        boolean writeRefused = false;
        try {
            cache.store("org-1", entry);
        } catch (IOException e) {
            writeRefused = e.getMessage().contains("chmod 600");
        }
        check("and storing into it throws as well, rather than adopting what is in it", writeRefused);
        check("no slot was written", !Files.readString(cache.file()).contains("org-1"));

        section("A session past the server's access window is dropped, not presented");
        setMode(cache.file(), "rw-------"); // the operator's chmod, which the refusal above named
        cache.store(entry);
        check("the mode the operator restored is kept", "rw-------".equals(modeOf(cache.file())));
        check("one millisecond before the TTL it is still presented",
              cache.load(NOW + SessionCache.TTL_MILLIS - 1) != null);
        cache.store(entry);
        check("at exactly the TTL it is gone",
              cache.load(NOW + SessionCache.TTL_MILLIS) == null);
        // The TOKEN is what the access window bounds, and the token is what goes. The file stays, holding
        // a name and no credential -- see "An expired slot keeps WHO it was" below for the full pair. What
        // must not survive is the secret, so that is what is read back off the disk here.
        check("and the token is gone from the file", noTokenOnDisk(cache.file(), "default"));
        check("while the name it was signed in under is still offered",
              cache.allSlots(NOW + SessionCache.TTL_MILLIS).stream()
                   .anyMatch(slot -> "operator".equals(slot.identity().username())));
        check("the TTL is the server's 30-minute access window, not a number of its own",
              SessionCache.TTL_MILLIS == 30 * 60 * 1000L);
        cache.clear();

        section("A malformed cache is cleared rather than half-trusted");
        Files.writeString(cache.file(), "token=\nstoredAt=notanumber\n");
        setMode(cache.file(), "rw-------");
        check("a cache with no usable token reads as no session", cache.load(NOW) == null);
        check("and is deleted", !Files.exists(cache.file()));

        section("A symbolic link at the cache path is refused, not written through");
        cache.clear();
        Path elsewhere = directory.resolve("elsewhere.properties");
        Files.writeString(elsewhere, "untouched\n");
        Files.createSymbolicLink(cache.file(), elsewhere);
        check("storing through a link is refused", refusesIO(() -> cache.store(entry)));
        check("and loading through one is refused", refusesIO(() -> cache.load(NOW)));
        check("the file it pointed at is untouched",
              "untouched\n".equals(Files.readString(elsewhere)));
        Files.delete(cache.file());
        Files.delete(elsewhere);

        section("Sign-out leaves nothing behind");
        cache.store(entry);
        cache.clear();
        check("the cache is gone after clear()", !Files.exists(cache.file()));
        check("and clearing again is not an error", clearTwiceSucceeds(cache));

        section("Several identities, each in its own slot");
        SessionCache.Entry operator = new SessionCache.Entry("operator-token", "operator",
                                                             Audience.BACK_OFFICE, "wss://example:443", NOW);
        SessionCache.Entry member = new SessionCache.Entry("member-token", "member@example.org",
                                                           Audience.FRONT_OFFICE, "wss://example:443", NOW);
        cache.store("org-1", operator);
        cache.store("booker", member);
        check("both are held at once", cache.slots(NOW).size() == 2);
        check("each keeps its OWN token", "operator-token".equals(cache.load(NOW, "org-1").token())
                                          && "member-token".equals(cache.load(NOW, "booker").token()));
        // The audience travels with the identity. One of these is a back-office session and the other is
        // not, and presenting either under the other's arm is a refusal the operator did not write.
        check("and its own audience", cache.load(NOW, "org-1").audience() == Audience.BACK_OFFICE
                                      && cache.load(NOW, "booker").audience() == Audience.FRONT_OFFICE);
        check("signing in makes that slot current, because it says who you want to be",
              "booker".equals(cache.currentSlot()));
        check("so the unnamed load presents it", "member-token".equals(cache.load(NOW).token()));
        cache.makeCurrent("org-1");
        check("switching changes what the unnamed load presents",
              "operator-token".equals(cache.load(NOW).token()));
        check("and the other slot is still there", cache.load(NOW, "booker") != null);
        check("a slot that was never written reads as nothing", cache.load(NOW, "nobody") == null);
        check("and listing marks exactly one as current",
              cache.slots(NOW).stream().filter(SessionCache.Slot::current).count() == 1);

        section("A slot expires on ITS OWN clock, and takes nothing else with it");
        // The hazard slots introduce is an identity that changes without being asked for. Expiry is where
        // that would happen by accident: a shared clock would empty the file the first time any one
        // identity went quiet for half an hour, and an operator mid-comparison would be signed out of all
        // of them at once with nothing on screen to say why.
        cache.store("stale", new SessionCache.Entry("stale-token", "old", Audience.BACK_OFFICE,
                                                    "wss://example:443", NOW - SessionCache.TTL_MILLIS));
        check("the expired slot reads as nothing", cache.load(NOW, "stale") == null);
        check("and is not among the LIVE slots",
              cache.slots(NOW).stream().noneMatch(slot -> slot.name().equals("stale")));
        check("while the live ones are untouched", cache.load(NOW, "org-1") != null
                                                   && cache.load(NOW, "booker") != null);
        check("one second before its TTL it is still live",
              cache.load(NOW + SessionCache.TTL_MILLIS - 1, "org-1") != null);

        section("An expired slot keeps WHO it was and loses only the secret");
        // The property the picker's grey rows rest on, and the one that could go wrong quietly: a slot
        // kept for its name must be impossible to present. Both halves are checked, because keeping the
        // identity and keeping the token are one line apart.
        SessionCache.Slot stale = cache.allSlots(NOW).stream()
            .filter(slot -> slot.name().equals("stale")).findFirst().orElse(null);
        check("the whole list still offers it", stale != null);
        check("with no session in it", stale != null && !stale.live() && stale.entry() == null);
        check("but with the username it had", stale != null && "old".equals(stale.identity().username()));
        check("and its arm", stale != null && stale.identity().audience() == Audience.BACK_OFFICE);
        check("and the server it was minted on",
              stale != null && "wss://example:443".equals(stale.identity().server()));
        check("the token is GONE from the file, not merely unreported",
              noTokenOnDisk(cache.file(), "stale"));
        // The pin asked for by name: whatever the file holds, a load answers with a usable session or with
        // nothing. A tokenless Entry reaching CallerSession.restore is the failure this forecloses.
        check("and load() still answers nothing for it", cache.load(NOW, "stale") == null);
        check("a second look does not re-expire or lose it",
              cache.allSlots(NOW).stream().anyMatch(slot -> slot.name().equals("stale")));
        check("the live ones are still live in the whole list",
              cache.allSlots(NOW).stream().filter(SessionCache.Slot::live).count() == 2);

        section("A slot says what it is, in words and not only in a colour");
        // The picker's row text, checked here because the window that draws it has no test root. The
        // "(expired)" is the load-bearing part: without it the only difference between a row that answers
        // a query and a row that asks for a password is the hue of a 14-pixel icon.
        SessionCache.Slot liveRow = cache.allSlots(NOW).stream()
            .filter(slot -> slot.name().equals("org-1")).findFirst().orElse(null);
        check("a live row names the slot and who is in it",
              liveRow != null && liveRow.describe().startsWith("org-1 · operator"));
        check("and does NOT say expired", liveRow != null && !liveRow.describe().contains("expired"));
        check("a remembered row says so in words",
              stale != null && stale.describe().contains("(expired)"));
        check("and still names who it was", stale != null && stale.describe().contains("old"));

        section("A remembered slot is forgotten, by signing out or by time");
        check("signing it out removes the name as well as the token",
              clearedAndGone(cache, "stale", NOW));
        // ITS OWN cache file. Walking the whole list at a far-future instant expires every token in it,
        // which would quietly sign the sections below out of slots they are about to assert are live --
        // the kind of cross-talk that makes a later failure look like a bug in the thing it is checking.
        SessionCache aged = new SessionCache(Files.createTempDirectory("read-scope-cli-aged"));
        aged.file().getParent().toFile().deleteOnExit();
        aged.store("ancient", new SessionCache.Entry("ancient-token", "long-ago", Audience.BACK_OFFICE,
                                                     "wss://example:443", NOW - SessionCache.TTL_MILLIS));
        check("it is offered while it is within its retention",
              aged.allSlots(NOW).stream().anyMatch(slot -> slot.name().equals("ancient")));
        long muchLater = NOW + SessionCache.REMEMBERED_MILLIS + 1;
        check("one kept past its retention is swept",
              aged.allSlots(muchLater).stream().noneMatch(slot -> slot.name().equals("ancient")));
        check("and nothing of it is left in the file", nothingOnDisk(aged.file(), "ancient"));
        check("signing in again clears the expired marker", reusedSlotIsLive(aged, NOW));

        // The clock runs from when the TOKEN died, not from when the tool next looked. Stamping the
        // moment of observation would mean a cache left alone for months started its thirty days on the
        // day somebody reopened it -- so the cache nobody touches would hold a colleague's name longest,
        // which is the opposite of what a retention rule is for.
        SessionCache forgotten = new SessionCache(Files.createTempDirectory("read-scope-cli-forgotten"));
        forgotten.file().getParent().toFile().deleteOnExit();
        long longDead = NOW - SessionCache.TTL_MILLIS - SessionCache.REMEMBERED_MILLIS;
        forgotten.store("abandoned", new SessionCache.Entry("abandoned-token", "someone-else",
                                           Audience.BACK_OFFICE, "wss://example:443", longDead));
        check("a token that died beyond the retention is never remembered at all",
              forgotten.allSlots(NOW).isEmpty());
        check("and nothing of it is written back", nothingOnDisk(forgotten.file(), "abandoned"));
        forgotten.store("abandoned", new SessionCache.Entry("abandoned-token", "someone-else",
                                           Audience.BACK_OFFICE, "wss://example:443", longDead));
        check("the single-slot load agrees with the list walk",
              forgotten.load(NOW, "abandoned") == null
              && nothingOnDisk(forgotten.file(), "abandoned"));
        // One millisecond on the other side of the line, to pin which clock is being read: measured from
        // storedAt this is still inside the window, measured from "now" it would be too and the check
        // would pass either way -- so the pair above, which only passes for the storedAt reading, is the
        // one that distinguishes them.
        forgotten.store("nearly", new SessionCache.Entry("nearly-token", "someone-else",
                                        Audience.BACK_OFFICE, "wss://example:443", longDead + 2));
        check("a token one millisecond inside the retention is still remembered",
              forgotten.allSlots(NOW).stream().anyMatch(slot -> slot.name().equals("nearly")));

        section("Signing out of the current slot leaves NOBODY current");
        // Not the next slot along. An operator who signs out of org-1 and runs a probe must be refused for
        // want of a session -- if the tool quietly promoted booker, the probe would answer, correctly, as
        // somebody the operator had not chosen, and nothing on screen would say so. That is the 28 November
        // leak with a different cause.
        cache.makeCurrent("org-1");
        cache.clear("org-1");
        check("the slot is gone", cache.load(NOW, "org-1") == null);
        check("the other one survived", cache.load(NOW, "booker") != null);
        check("and NOTHING is presented until somebody chooses", cache.load(NOW) == null);
        check("the choice is still offered", cache.slots(NOW).size() == 1);

        section("Signing out of a slot you were NOT using leaves you exactly where you were");
        // The other half of the rule above, and the half that was missing: the first version of this check
        // only ever cleared the CURRENT slot, so nothing contradicted a sign-out message that announced
        // "NOBODY is current" whatever had been cleared. On staging it announced it while the operator was
        // still signed in as somebody else.
        cache.store("org-1", operator);
        cache.store("booker", member);
        cache.makeCurrent("org-1");
        cache.clear("booker");
        check("the slot signed out of is gone", cache.load(NOW, "booker") == null);
        check("and you are STILL the one you were", "operator-token".equals(cache.load(NOW).token()));
        check("which the listing agrees with",
              cache.slots(NOW).stream().anyMatch(SessionCache.Slot::current));
        cache.clear("org-1");

        section("The last slot out deletes the file");
        cache.store("booker", member);
        cache.clear("booker");
        check("no empty credential file is left behind", !Files.exists(cache.file()));

        section("A file written before slots existed still signs you in");
        // An operator upgrading mid-session keeps the session they are in the middle of. Written by hand in
        // the old shape rather than by an old build, because the old build is gone.
        Files.writeString(cache.file(), "token=legacy-token\nusername=operator\naudience=back-office\n"
                                        + "server=wss://example:443\nstoredAt=" + NOW + "\n");
        setMode(cache.file(), "rw-------");
        check("it reads as the default slot", "legacy-token".equals(cache.load(NOW).token()));
        check("with its fields intact", "operator".equals(cache.load(NOW).username())
                                        && cache.load(NOW).audience() == Audience.BACK_OFFICE);
        check("named as the default slot", SessionCache.DEFAULT_SLOT.equals(cache.currentSlot()));
        cache.store("org-1", operator);
        check("and the next write keeps it, in the new shape",
              "legacy-token".equals(cache.load(NOW, SessionCache.DEFAULT_SLOT).token())
              && Files.readString(cache.file()).contains(SessionCache.DEFAULT_SLOT + ".token="));
        check("with no ambiguous bare key left over",
              !Files.readString(cache.file()).contains("\ntoken="));
        cache.clear();

        section("A slot name cannot make the file ambiguous");
        // The format is '<slot>.<field>', so a dot in a name would make a.b.token unreadable: slot 'a.b'
        // field 'token', or slot 'a' field 'b.token'? And a slot called 'token' would write token.token
        // beside a legacy bare token=, which is the one thing the migration above has to be able to tell
        // apart. Both are refused at the door rather than handled.
        check("a dot is refused", SessionCache.slotNameProblem("a.b") != null);
        check("a field name is refused", SessionCache.slotNameProblem("token") != null);
        check("'current' is refused", SessionCache.slotNameProblem("current") != null);
        check("an empty name is refused", SessionCache.slotNameProblem("") != null);
        check("whitespace is refused", SessionCache.slotNameProblem("two words") != null);
        check("an upper-case name is refused", SessionCache.slotNameProblem("Org-1") != null);
        check("and an ordinary one is not", SessionCache.slotNameProblem("org-1") == null);
        check("nor is one with an underscore", SessionCache.slotNameProblem("day_course") == null);
        check("storing under a refused name throws rather than writing", refusesName(cache, entry));

        section("Writing leaves nothing half-done, and nothing behind");
        // Every change here is read-modify-write over the whole file. Two processes doing that at once
        // both read the same before-state and the later write drops the other's slot -- silently, which
        // is what makes it worth a lock rather than a convention. PROVED by running two JVMs against one
        // directory, forty slots each: with the lock, 80/80 survive; with it disabled, b=0 and one process
        // died on the temp file. That probe needs two processes, so it cannot live in this check; what
        // follows is the part a single process can show.
        cache.store("org-1", operator);
        check("no half-written file is left beside the cache",
              noStrayWritingFile(cache.file()));
        // The lock is held on an inode, and clear() deletes the cache -- so the lock lives in a file of
        // its own that is created once and never removed. Lock the cache itself and the lock stops meaning
        // anything the moment somebody signs out.
        check("the lock file exists once the cache has been used", Files.exists(lockFileOf(cache.file())));
        cache.clear();
        check("and it survives a sign-out, because that is the point of it",
              Files.exists(lockFileOf(cache.file())));

        section("The lock is re-entrant, because these methods call each other");
        // store() asks currentSlot(); load() may clear() an expired slot. A second FileChannel.lock() in
        // one JVM throws OverlappingFileLockException rather than waiting, so without a depth count the
        // first nested call fails outright. Every section above this one exercised that; this says so.
        cache.store("org-1", operator);          // store -> currentSlot
        cache.makeCurrent("org-1");
        cache.store(operator);                   // store(Entry) -> currentSlot -> store(slot, entry)
        check("nested calls complete rather than throwing", cache.load(NOW, "org-1") != null);
        cache.clear();

        section("The token never reaches a log line through toString");
        String printed = entry.toString();
        check("toString does not contain the token", !printed.contains("a-token-shaped-string"));
        check("toString says the token is redacted", printed.contains("***"));
        check("but it still names the caller, so a log line identifies the session",
              printed.contains("operator"));

        System.exit(report("SessionCacheCheck"));
    }

    interface IoAction {
        void run() throws IOException;
    }

    static boolean refusesIO(IoAction action) {
        try {
            action.run();
            return false;
        } catch (IOException e) {
            return e.getMessage() != null && e.getMessage().contains("symbolic link");
        }
    }

    /** The lock's own file: created once beside the cache, never deleted. */
    static Path lockFileOf(Path cacheFile) {
        return cacheFile.resolveSibling(cacheFile.getFileName() + ".lock");
    }

    /** Whether any half-written temp file was left beside the cache. */
    static boolean noStrayWritingFile(Path cacheFile) throws IOException {
        try (var entries = Files.list(cacheFile.getParent())) {
            return entries.noneMatch(f -> f.getFileName().toString().contains(".writing"));
        }
    }

    static boolean refusesName(SessionCache cache, SessionCache.Entry entry) {
        try {
            cache.store("a.b", entry);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        } catch (IOException e) {
            return false;   // Refused for the wrong reason, which is not the same as refused.
        }
    }

    /**
     * Whether the file holds no token for this slot — read as text, because that is where it would be.
     *
     * <p>A missing file counts, and the guard is not a nicety: without it this throws when the slot was
     * deleted outright, and an exception aborts the whole check class — so a regression that deleted too
     * much would take the checks that WOULD have named it down with it, and print nothing that says so.
     */
    static boolean noTokenOnDisk(Path cacheFile, String slot) throws IOException {
        return !Files.exists(cacheFile)
               || Files.readAllLines(cacheFile).stream().noneMatch(l -> l.startsWith(slot + ".token="));
    }

    /** Whether the file mentions this slot at all. */
    static boolean nothingOnDisk(Path cacheFile, String slot) throws IOException {
        return !Files.exists(cacheFile)
               || Files.readAllLines(cacheFile).stream().noneMatch(l -> l.startsWith(slot + "."));
    }

    static boolean clearedAndGone(SessionCache cache, String slot, long now) throws IOException {
        cache.clear(slot);
        return cache.allSlots(now).stream().noneMatch(s -> s.name().equals(slot))
               && nothingOnDisk(cache.file(), slot);
    }

    /**
     * A slot that expired and was signed into again must read as live, with no marker left over.
     *
     * <p>Expires it here rather than taking one that happens to be stale, so the check cannot pass against
     * a slot that was never remembered in the first place.
     */
    static boolean reusedSlotIsLive(SessionCache cache, long now) throws IOException {
        String slot = "reused";
        cache.store(slot, new SessionCache.Entry("first-token", "someone", Audience.BACK_OFFICE,
                                                 "wss://example:443", now - SessionCache.TTL_MILLIS));
        if (cache.allSlots(now).stream().filter(s -> s.name().equals(slot)).anyMatch(SessionCache.Slot::live))
            return false;   // it has to be remembered before signing in again proves anything
        cache.store(slot, new SessionCache.Entry("second-token", "someone", Audience.BACK_OFFICE,
                                                 "wss://example:443", now));
        return cache.allSlots(now).stream()
                    .filter(s -> s.name().equals(slot)).allMatch(SessionCache.Slot::live)
               && Files.readAllLines(cache.file()).stream()
                       .noneMatch(l -> l.startsWith(slot + ".expiredAt="));
    }

    static boolean clearTwiceSucceeds(SessionCache cache) {
        try {
            cache.clear();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static String modeOf(Path file) throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        return view == null ? "rw-------" /* nothing to check on this filesystem */
                            : PosixFilePermissions.toString(view.readAttributes().permissions());
    }

    static void setMode(Path file, String mode) throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view != null)
            view.setPermissions(PosixFilePermissions.fromString(mode));
    }
}
