package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Where signed-in sessions are kept between one-shot invocations — and the one new secret this tool creates.
 *
 * <h3>What is in here, stated plainly</h3>
 *
 * <p>Live session tokens at rest: bearer credentials for real callers, which until they expire ARE those
 * callers. Anyone who can read this file can read whatever those callers can read, from anywhere. It exists
 * because one-shot invocation without a cache means a password prompt per probe, which in practice means
 * nobody runs the probes.
 *
 * <p>The arrangement copied here is {@code scripts/agent-db/psql-staging}'s: an agent may USE a cached
 * session, by running a probe, and may not READ the cache, because the path is denied to it. That split is
 * what makes a cached credential acceptable at all, and it only holds while the CLI never prints a token
 * and never takes its path from an argument — both of which are properties of this class, not conventions.
 *
 * <h3>Several sessions, deliberately in ONE file</h3>
 *
 * <p>A run can hold more than one identity at a time — a back-office operator, a member, a guest — each in a
 * named <b>slot</b>, with one of them current. Comparing what two callers may read is the question this tool
 * exists to answer, and before slots the only way to ask it was to sign out and sign in again, which meant
 * the two answers could never be put side by side in one session.
 *
 * <p><b>One file rather than one file per slot, and the reason is the deny rules.</b> They and the
 * credential guard match on {@link #FILE_NAME} as a literal. Spreading slots over
 * {@code …-session-org-1.properties} and friends would mean widening a credential-guard pattern into a glob
 * for no gain, and a pattern that is wider than it needs to be is one that will one day match something
 * nobody meant it to. A keyed file stays exactly as covered as the single-session file it replaces.
 *
 * <p>It does mean more tokens behind one mode-600 file. That is a larger prize for anyone who gets to read
 * it — but they are the same operator's own sessions on the same machine, and anyone who can read this file
 * can read any sibling of it too. The concentration buys nothing an attacker did not already have.
 *
 * <h3>The four things that bound it</h3>
 *
 * <ul>
 *   <li><b>{@code conf/}, which is gitignored</b> — the directory this repository already keeps credentials
 *       in, so it is covered by the rules and habits that already exist rather than inventing a new place.</li>
 *   <li><b>Mode 600, enforced on write and CHECKED on read.</b> A cache that anyone else on the machine can
 *       read is refused rather than used: the check is the half that matters, because a file created once
 *       with the wrong umask stays wrong forever and nothing would otherwise notice.</li>
 *   <li><b>{@link #TTL_MILLIS}, thirty minutes, PER SLOT.</b> Not a round number chosen for comfort — it is
 *       {@code SessionLifetime.ACCESS_WINDOW_BASE_MILLIS}, the window after which the server stops accepting
 *       the token for action anyway. A one-shot CLI holds no renewal loop, so a cache older than that is
 *       already worthless; expiring it here means a stale token is deleted rather than presented, and the
 *       operator gets a sign-in prompt instead of an unexplained refusal. Slots expire on their own clocks,
 *       so one going stale removes one token and leaves the others alone.</li>
 *   <li><b>A denied path.</b> The repository's {@code permissions.deny} rules and credential guard name this
 *       file, exactly as they name the datasource and secret-variables files.</li>
 * </ul>
 *
 * <h3>What outlives a token, and what that costs</h3>
 *
 * <p>An expired slot is not deleted: the token goes and the <b>name, username, arm and server stay</b>, as
 * an {@link Identity}, so a window can go on offering it as somebody to sign in as. The operator signs in
 * as the same four or five people all day, and re-typing a username and picking an arm each time is the
 * friction that stops the probes being run — the same reasoning that justified caching anything here.
 *
 * <p><b>Nothing kept this way is a credential.</b> A username opens nothing; the token is the only thing
 * that authorises, and the thirty-minute bound on it is exactly what it was. So the prize behind this file
 * does not grow with a remembered slot the way it grows with a cached token.
 *
 * <p>What it does add is <b>personal data at rest with a longer life than the secret</b> — colleagues'
 * usernames, which are usually their work email addresses. Three things bound that, and they are the
 * reason this was acceptable rather than merely convenient: it is the same mode-600, gitignored, denied
 * file the tokens are in, so nothing new is exposed and no new path has to be covered;
 * {@link #REMEMBERED_MILLIS} forgets it after thirty days without anybody deciding to; and
 * {@link #clear(String)} — which is what {@code signout} and the window's Forget both call — removes it
 * at once.
 *
 * @author Claude Code
 */
public final class SessionCache {

    /** The file name, which is also the literal the deny rules and the credential guard match on. */
    public static final String FILE_NAME = "read-scope-cli-session.properties";

    /**
     * The slot a run uses when nobody has named one — and the slot a file written before slots existed is
     * read as, so that upgrading does not sign anybody out.
     */
    public static final String DEFAULT_SLOT = "default";

    /**
     * How long a cached session may be presented. See the class comment: this is the server's access window,
     * so it is the point past which the token would be refused in any case.
     */
    public static final long TTL_MILLIS = 30 * 60 * 1000L;

    /**
     * How long a slot's NAME AND USERNAME outlive the token that has gone from it.
     *
     * <p>A slot whose token has expired keeps everything about itself except the secret, so the picker can
     * go on offering it as somebody to be rather than forgetting an identity the operator signs in as
     * several times a day. See {@link Identity}: what is kept is not a credential, and the thirty-minute
     * bound above is untouched by it.
     *
     * <p>It is still personal data — a colleague's username on a colleague's machine — so it is bounded
     * rather than kept for ever. Thirty days is long enough that a fortnight away does not lose the list,
     * and short enough that a tool somebody stopped using stops holding their name. Nothing turns on the
     * exact figure; what matters is that it is finite, and that {@link #clear(String)} is the way to make
     * it immediate.
     */
    public static final long REMEMBERED_MILLIS = 30L * 24 * 60 * 60 * 1000L;

    /** When this slot's token stopped being usable: its own clock, not the moment anybody looked. */
    private static long tokenExpiryOf(Entry entry) {
        return entry.storedAtMillis() + TTL_MILLIS;
    }

    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");

    private static final String TOKEN_KEY = "token";
    private static final String USERNAME_KEY = "username";
    private static final String AUDIENCE_KEY = "audience";
    private static final String SERVER_KEY = "server";
    private static final String STORED_AT_KEY = "storedAt";

    /**
     * When the token was dropped — and the one thing that tells a REMEMBERED slot from a broken one.
     *
     * <p>Both have fields and no token. Without a marker the two are indistinguishable, and the reader
     * that deletes a half-written slot would delete every remembered one on its first pass. It doubles as
     * the clock for {@link #REMEMBERED_MILLIS}, which is why it is a timestamp and not a flag.
     */
    private static final String EXPIRED_AT_KEY = "expiredAt";

    /**
     * Whether the server said this session is a restricted-read one, written only when it did.
     *
     * <p>A NOTE FOR THE TOOL, NOT A CONTROL. The server holds such a session to its short list whatever
     * this file says; the field exists so a command can tell the one kind of session an unattended run
     * may present to a host that is neither staging nor local from every other kind. Absent means no,
     * which is the safe reading of a file written before the field existed.
     */
    private static final String RESTRICTED_READ_KEY = "restrictedRead";

    private static final String[] ENTRY_KEYS =
        {TOKEN_KEY, USERNAME_KEY, AUDIENCE_KEY, SERVER_KEY, STORED_AT_KEY, RESTRICTED_READ_KEY};

    /**
     * Every field a slot may carry, which is what {@link #write} emits and {@link #clear(String)} removes.
     *
     * <p>Separate from {@link #ENTRY_KEYS}, which is the subset a live {@link Entry} is made of. Keeping
     * one list for both was the first thing tried and it fails twice over: {@code write} would drop
     * {@code expiredAt} on the next save, un-remembering every slot, and {@code clear} would leave it
     * behind, so a forgotten slot would come back as a nameless ghost in the picker.
     */
    private static final String[] SLOT_KEYS =
        {TOKEN_KEY, USERNAME_KEY, AUDIENCE_KEY, SERVER_KEY, STORED_AT_KEY, RESTRICTED_READ_KEY, EXPIRED_AT_KEY};

    /** Names which slot the one-shot commands present. A slot's own keys are {@code <slot>.token} and so on. */
    private static final String CURRENT_KEY = "current";

    /**
     * A cached session. {@code token} is the secret; everything else is there so a run can refuse a cache that
     * belongs to a different caller, audience or server rather than silently probing as somebody else.
     */
    public record Entry(String token, String username, Audience audience, String server, long storedAtMillis,
                        boolean restrictedRead) {

        /** An ordinary session: every way in but a restricted-read device login makes one of these. */
        public Entry(String token, String username, Audience audience, String server, long storedAtMillis) {
            this(token, username, audience, server, storedAtMillis, false);
        }

        /** The same session, recorded as the restricted-read one the server's principal said it is. */
        public Entry asRestrictedRead() {
            return new Entry(token, username, audience, server, storedAtMillis, true);
        }

        /** Redacted, because this record is the kind of thing that ends up in a log line by accident. */
        @Override
        public String toString() {
            return "SessionCache.Entry[username=" + username + ", audience=" + (audience == null ? null : audience.optionValue())
                   + ", server=" + server + ", storedAt=" + storedAtMillis
                   + ", restrictedRead=" + restrictedRead + ", token=***]";
        }
    }

    /**
     * Who a slot is, with no credential in it — what survives the token's expiry.
     *
     * <p>Everything here is already visible in the picker, and none of it authorises anything: a username
     * without a token opens nothing. That is the whole reason this can outlive {@link #TTL_MILLIS} while
     * the token cannot, and why this record, unlike {@link Entry}, has no redacting {@code toString}.
     *
     * @param signedInAtMillis when the session this is left over from was minted — for saying how long ago
     */
    public record Identity(String username, Audience audience, String server, long signedInAtMillis) {
        static Identity of(Entry entry) {
            return new Identity(entry.username(), entry.audience(), entry.server(), entry.storedAtMillis());
        }
    }

    /**
     * A slot and what is in it, for listing.
     *
     * <p>{@code entry} carries a token, so a slot holding one is as sensitive as a token. It is <b>null
     * exactly when the slot is remembered rather than live</b> — the token has expired and been dropped,
     * and only {@code identity} is left. {@code identity} is never null, so a caller that wants to say who
     * a slot is never has to ask which of the two it is holding.
     */
    public record Slot(String name, boolean current, Entry entry, Identity identity) {

        static Slot live(String name, boolean current, Entry entry) {
            return new Slot(name, current, entry, Identity.of(entry));
        }

        static Slot remembered(String name, boolean current, Identity identity) {
            return new Slot(name, current, null, identity);
        }

        /** Whether there is still a token to present. */
        public boolean live() {
            return entry != null;
        }

        /**
         * One line naming this slot, for a picker or a listing.
         *
         * <p>HERE rather than in the window that draws it, and that is the only reason this method exists
         * on a data type: the window has no test root, so a string built in a cell factory is a string
         * nothing can check — and the two words that matter most in it are the ones that say whether
         * picking this row will answer a query or ask for a password.
         *
         * <p>"(expired)" is written out rather than left to the grey icon beside it. A picker that
         * distinguishes a usable identity from an unusable one by hue alone excludes exactly the people
         * most likely to choose the wrong one, and the cost of saying it is nine characters.
         */
        public String describe() {
            return name + " · " + (identity == null ? "?" : identity.username())
                   + (live() ? "" : "  (expired)")
                   + (current ? "  (terminal's)" : "");
        }

        @Override
        public String toString() {
            return "SessionCache.Slot[name=" + name + ", current=" + current + ", entry=" + entry + "]";
        }
    }

    private final Path file;

    /**
     * @param confDirectory the {@code conf/} directory; the file name is this class's, never a caller's, so
     *                      that no command line can ever name the cache and so the deny rules have one literal
     *                      to match
     */
    public SessionCache(Path confDirectory) {
        this.file = confDirectory.resolve(FILE_NAME);
    }

    /** The cache file, for refusal messages. Naming it is fine; printing its contents is not. */
    public Path file() {
        return file;
    }

    // ------------------------------------------------------- one writer at a time, across processes

    /**
     * Runs an action with this machine's cache lock held, so two programs cannot lose each other's work.
     *
     * <h3>What goes wrong without it</h3>
     *
     * <p>Every change here is read-modify-write: read the whole file, alter one slot, write the whole file
     * back. Two processes doing that at once both read the same before-state and the second write wins
     * entirely — the first one's slot is gone, with no error anywhere and nothing in the file to say a
     * write was lost. It mattered little while one terminal was the only caller; it stops being theoretical
     * the moment a window and a terminal are open together, which is the point of having both.
     *
     * <h3>Why a separate lock file</h3>
     *
     * <p>The cache itself is deleted and recreated by {@code clear()}, and a lock is held on an inode
     * rather than a name: lock the cache and the lock stops meaning anything the moment somebody removes
     * it. The {@code .lock} beside it is created once and never deleted, so the thing being locked
     * outlives everything it protects. It holds nothing, which is why it needs no rules of its own —
     * though it is covered by the same deny pattern anyway, being named after the file it guards.
     *
     * <h3>Re-entrant within the JVM, because these methods call each other</h3>
     *
     * <p>{@code store()} asks {@code currentSlot()}, {@code load()} may {@code clear()} an expired slot. A
     * second {@code FileChannel.lock()} in one JVM throws {@code OverlappingFileLockException} rather than
     * waiting, so the depth count is not a nicety: without it the first nested call fails. Static rather
     * than per-instance for the same reason — this tool makes a new {@code SessionCache} wherever it needs
     * one, and they are all the same file.
     *
     * <p>Not thread-safe, and deliberately not made so: every caller here is one command on one thread,
     * and a lock that pretended otherwise would invite a design this tool does not have.
     */
    private static int lockDepth;
    private static FileChannel lockChannel;
    private static FileLock heldLock;

    private interface CacheAction<T> {
        T run() throws IOException;
    }

    private <T> T locked(CacheAction<T> action) throws IOException {
        if (lockDepth == 0) {
            Files.createDirectories(file.getParent());
            Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
            if (!Files.exists(lockFile))
                try {
                    Files.createFile(lockFile, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
                } catch (FileAlreadyExistsException e) {
                    // Another process won the create; it is an empty file either way.
                }
            lockChannel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
            heldLock = lockChannel.lock();   // Blocks; the OS releases it if this process dies holding it.
        }
        lockDepth++;
        try {
            return action.run();
        } finally {
            if (--lockDepth == 0) {
                try {
                    heldLock.release();
                } finally {
                    lockChannel.close();
                    heldLock = null;
                    lockChannel = null;
                }
            }
        }
    }

    /**
     * Why this is not a usable slot name, or null when it is.
     *
     * <p>Narrow on purpose. {@code .} is the separator the format is built on, so a dot in a name would make
     * {@code a.b.token} ambiguous between slot {@code a.b} and a field {@code b.token} of slot {@code a}. The
     * five field names and {@code current} are refused because a slot called {@code token} would write
     * {@code token.token} beside a legacy {@code token=} and leave a reader guessing which is which. The rest
     * — lower case, digits, dash, underscore — is what a properties key can carry without quoting, and what
     * somebody will type at a prompt without thinking about it.
     */
    public static String slotNameProblem(String name) {
        if (name == null || name.isBlank())
            return "a slot needs a name";
        if (!name.matches("[a-z0-9][a-z0-9_-]*"))
            return "'" + name + "' is not a usable slot name: lower-case letters, digits, '-' and '_', starting"
                   + " with a letter or digit";
        if (name.length() > 32)
            return "'" + name + "' is too long for a slot name (32 characters at most)";
        if (CURRENT_KEY.equals(name))
            return "'" + name + "' is reserved: it is the key naming which slot is current";
        for (String field : SLOT_KEYS)
            if (field.equals(name))
                return "'" + name + "' is reserved: it is one of a slot's own field names";
        return null;
    }

    /**
     * The current slot's session, or null when there is none to present.
     *
     * <p>Null covers "no file", "no such slot", "expired" and "unreadable", and in the expired case it also
     * DELETES that slot, so a dead token does not sit on disk until somebody remembers it. An over-permissive
     * file is the one case that throws instead: deleting it would hide a misconfiguration that is worth
     * seeing, and using it would be the thing this guards against.
     */
    public Entry load(long nowMillis) throws IOException {
        return locked(() -> load(nowMillis, currentSlot()));
    }

    /** One named slot's session, or null. {@link #load(long)} with the current slot's name. */
    public Entry load(long nowMillis, String slot) throws IOException {
        return locked(() -> loadHoldingLock(nowMillis, slot));
    }

    private Entry loadHoldingLock(long nowMillis, String slot) throws IOException {
        Properties properties = read();
        if (properties == null)
            return null;
        Entry entry = entryOf(properties, slot);
        if (entry == null) {
            // Keys but no usable token: EITHER a slot deliberately kept after its token expired, which is
            // left exactly as it is, OR a half-written or corrupted one. The marker is what tells them
            // apart; without it this line would delete every remembered slot on the first read after it
            // was remembered, which is to say immediately and invisibly.
            //
            // A broken slot is removed rather than left to be re-read and re-refused for ever -- what a
            // single-session file did before slots, and the reason is unchanged. A slot that was never
            // written has no keys and is left alone, so asking about a name nobody used does not rewrite
            // the file.
            if (!isRemembered(properties, slot) && hasAnyField(properties, slot))
                clear(slot);
            return null;
        }
        if (nowMillis - entry.storedAtMillis() >= TTL_MILLIS) {
            // ONE SLOT, not the file. An operator with four identities loses the one that timed out, which is
            // the only one that stopped working; taking the rest with it would make a long session unusable
            // the first time any of them went quiet for half an hour.
            //
            // And the TOKEN, not the slot: what expires is the credential, and the picker goes on offering
            // the identity so that signing in again is a click rather than a form. Nothing below this line
            // can present it -- the entry is gone from the file along with the secret, so the only thing
            // load() can ever return is a live session.
            //
            // Unless it is ALSO past its remembrance, in which case there is nothing worth keeping and the
            // slot goes whole. Same rule as the list walk, so asking about one slot and listing them all
            // cannot disagree about whether a name is still held.
            if (nowMillis - tokenExpiryOf(entry) >= REMEMBERED_MILLIS)
                clear(slot);
            else
                expireHoldingLock(slot);
            return null;
        }
        return entry;
    }

    /**
     * Every slot holding a LIVE session, the current one marked.
     *
     * <p>The contract the one-shot commands are written against: every slot returned has a token, so
     * {@code slot.entry()} is never null here. A slot whose token has expired is not in this list — it is
     * in {@link #allSlots}, with the token gone and its identity kept.
     *
     * <p>Ordered by name rather than by age, because this is read as a list of who you can be and a list that
     * reorders itself between two readings is one nobody trusts.
     */
    public List<Slot> slots(long nowMillis) throws IOException {
        return locked(() -> allSlotsHoldingLock(nowMillis).stream().filter(Slot::live).toList());
    }

    /**
     * Every slot, live or merely remembered, the current one marked.
     *
     * <p>For a front end that stays open — a window, where the same handful of identities are signed in
     * and out of all day. A remembered slot is somebody to sign in AS, not somebody you are: it carries no
     * token, so nothing can be asked with it, and the only thing it saves is typing.
     *
     * <p>Two kinds of pruning happen here, on the way past and in that order: a token past
     * {@link #TTL_MILLIS} is dropped and its slot kept, and a slot remembered past
     * {@link #REMEMBERED_MILLIS} is forgotten outright, along with a slot too damaged to say who it is.
     */
    public List<Slot> allSlots(long nowMillis) throws IOException {
        return locked(() -> allSlotsHoldingLock(nowMillis));
    }

    private List<Slot> allSlotsHoldingLock(long nowMillis) throws IOException {
        Properties properties = read();
        if (properties == null)
            return List.of();
        String current = currentSlotOf(properties);
        List<Slot> slots = new ArrayList<>();
        // Collected and applied afterwards rather than written inside the walk: every one of these writes
        // the whole file, and rewriting it under the iteration would be reading one state while building
        // another. The lock is held throughout, so nothing can get in between.
        List<String> expiring = new ArrayList<>();
        List<String> forgetting = new ArrayList<>();
        for (String name : slotNames(properties)) {
            boolean isCurrent = name.equals(current);
            Entry entry = entryOf(properties, name);
            if (entry != null) {
                if (nowMillis - entry.storedAtMillis() < TTL_MILLIS) {
                    slots.add(Slot.live(name, isCurrent, entry));
                } else if (nowMillis - tokenExpiryOf(entry) >= REMEMBERED_MILLIS) {
                    // Expired AND already past its remembrance -- a cache nobody has opened for months.
                    // Without this it would be "remembered" for the first time here and kept a further
                    // thirty days, so the quietest cache would be the one that held a name longest.
                    forgetting.add(name);
                } else {
                    expiring.add(name);
                    slots.add(Slot.remembered(name, isCurrent, Identity.of(entry)));
                }
                continue;
            }
            Identity identity = rememberedOf(properties, name);
            long expiredAt = parseLong(properties.getProperty(name + "." + EXPIRED_AT_KEY));
            // Nothing usable to offer, or kept long enough. A slot with a marker but no username cannot be
            // offered as anybody, so it is swept here rather than drawn as a nameless row.
            if (identity == null || nowMillis - expiredAt >= REMEMBERED_MILLIS)
                forgetting.add(name);
            else
                slots.add(Slot.remembered(name, isCurrent, identity));
        }
        for (String name : expiring)
            expireHoldingLock(name);
        for (String name : forgetting)
            clearHoldingLock(name);
        return slots;
    }

    /**
     * Drops one slot's token and keeps everything else, so the picker can still offer it.
     *
     * <p>The secret is removed from the file, not blanked: a key with an empty value is still a key, and
     * the next reader would have to decide what an empty token means. {@link #entryOf} then cannot build
     * an {@link Entry} for this slot however it is asked, which is what makes "{@code load} never returns
     * an expired session" a property of the data rather than of the three call sites that check.
     *
     * <p><b>The marker records when the TOKEN DIED, not when this ran.</b> Nothing sweeps this file on a
     * timer — it is swept when somebody opens the tool — so stamping the moment of observation would mean
     * a cache left alone for three months started its thirty days on the day it was next opened, and the
     * least-used cache held a colleague's name the longest. Taken from {@code storedAt}, which a
     * remembered slot keeps, so {@link #REMEMBERED_MILLIS} measures what its name says.
     */
    private void expireHoldingLock(String slot) throws IOException {
        Properties properties = read();
        if (properties == null)
            return;
        Entry entry = entryOf(properties, slot);
        if (entry == null)
            return;   // somebody got here first; the token is already gone and the marker already set
        properties.remove(slot + "." + TOKEN_KEY);
        properties.setProperty(slot + "." + EXPIRED_AT_KEY, String.valueOf(tokenExpiryOf(entry)));
        write(properties);
    }

    /** Which slot the one-shot commands present. Named even when its session has gone — see {@link #clear(String)}. */
    public String currentSlot() throws IOException {
        return locked(() -> {
            Properties properties = read();
            return properties == null ? DEFAULT_SLOT : currentSlotOf(properties);
        });
    }

    /**
     * Points the one-shot commands at a slot. It is the caller's job to have checked there is a live session
     * in it first: this writes a name, and a name is not a session.
     */
    public void makeCurrent(String slot) throws IOException {
        locked(() -> {
            makeCurrentHoldingLock(slot);
            return null;
        });
    }

    private void makeCurrentHoldingLock(String slot) throws IOException {
        requireUsableName(slot);
        Properties properties = read();
        if (properties == null)
            properties = new Properties();
        properties.setProperty(CURRENT_KEY, slot);
        write(properties);
    }

    /** Writes the session into the current slot. */
    public void store(Entry entry) throws IOException {
        locked(() -> {
            store(currentSlot(), entry);
            return null;
        });
    }

    /**
     * Writes the session into a named slot and makes it current — because signing in as somebody is also
     * saying who you want to be, and a sign-in that left the previous identity current would hand the next
     * command to the wrong caller.
     *
     * <p>Creates the file mode 600, and re-applies that mode if it already existed.
     *
     * <p><b>Refuses an over-permissive file rather than repairing it</b>, which is a change from the days of
     * one session per file. A store then truncated and wrote, so it trusted nothing and could fix the mode on
     * its way past. A store now has to READ, to keep the other slots — and a file the group or the world can
     * write may hold slots somebody else put there, which reading them back would adopt and later present as
     * this operator's own. {@link #clear()} deletes without reading, so throwing the file away is always
     * available; the refusal names {@code chmod 600} for keeping it.
     */
    public void store(String slot, Entry entry) throws IOException {
        locked(() -> {
            storeHoldingLock(slot, entry);
            return null;
        });
    }

    private void storeHoldingLock(String slot, Entry entry) throws IOException {
        requireUsableName(slot);
        Properties properties = read();
        if (properties == null)
            properties = new Properties();
        put(properties, slot, TOKEN_KEY, entry.token());
        put(properties, slot, USERNAME_KEY, entry.username());
        put(properties, slot, AUDIENCE_KEY, entry.audience() == null ? null : entry.audience().optionValue());
        put(properties, slot, SERVER_KEY, entry.server());
        put(properties, slot, STORED_AT_KEY, String.valueOf(entry.storedAtMillis()));
        // Removed when false, so a slot that held a restricted-read session never lends the mark to the
        // ordinary one signed in over it.
        put(properties, slot, RESTRICTED_READ_KEY, entry.restrictedRead() ? "true" : null);
        // A slot that was remembered is live again, so the marker goes. Left behind it would say a token
        // had been dropped from a slot that is holding one, which is the kind of contradiction a later
        // reader resolves by guessing.
        properties.remove(slot + "." + EXPIRED_AT_KEY);
        properties.setProperty(CURRENT_KEY, slot);
        write(properties);
    }

    /** Deletes the whole cache, every slot in it. Used by a sign-out that means all of them. */
    public void clear() throws IOException {
        locked(() -> Files.deleteIfExists(file));
    }

    /**
     * Removes one slot, leaving the others.
     *
     * <p><b>If it was the current one, nothing takes its place.</b> The next command then refuses for want of
     * a session rather than quietly running as whoever happens to be left, which is the whole hazard slots
     * introduce: an identity that changes without being asked for produces a plausible number from the wrong
     * caller. The refusal is the place to list what IS available.
     *
     * <p><b>Forgets the identity too, not only the token.</b> That is what makes this the way to remove a
     * remembered slot, and it is also why {@code signout} needs no change to mean what it always meant: an
     * expiry is the clock running out and keeps the name, while signing out is somebody saying they are
     * done with it, and leaving a row behind after that would be the surprise.
     *
     * <p>Deletes the file outright once the last slot has gone, so no empty credential file lingers.
     */
    public void clear(String slot) throws IOException {
        locked(() -> {
            clearHoldingLock(slot);
            return null;
        });
    }

    private void clearHoldingLock(String slot) throws IOException {
        Properties properties = read();
        if (properties == null)
            return;
        for (String field : SLOT_KEYS)
            properties.remove(slot + "." + field);
        if (slotNames(properties).isEmpty()) {
            clear();
            return;
        }
        write(properties);
    }

    /**
     * Why this file's permissions make it unfit to hold a token, or null when they do not.
     *
     * <p>Returns null on a filesystem with no POSIX view at all rather than refusing: there is nothing to
     * check and nothing to fix, and failing there would make the tool unusable on that platform for a reason
     * unrelated to its own correctness.
     */
    public String permissionProblem() throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view == null)
            return null;
        Set<PosixFilePermission> permissions = view.readAttributes().permissions();
        StringBuilder problems = new StringBuilder();
        if (permissions.contains(PosixFilePermission.GROUP_READ) || permissions.contains(PosixFilePermission.GROUP_WRITE))
            problems.append("it is readable or writable by the group");
        if (permissions.contains(PosixFilePermission.OTHERS_READ) || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
            if (problems.length() > 0)
                problems.append(" and ");
            problems.append("it is readable or writable by everybody");
        }
        return problems.length() == 0 ? null : problems.toString();
    }

    // ---------------------------------------------------------------- the file

    /** The file's contents, or null when there is no file. Refuses an over-permissive one. */
    private Properties read() throws IOException {
        refuseSymbolicLink();
        if (!Files.exists(file))
            return null;
        String permissionProblem = permissionProblem();
        if (permissionProblem != null)
            throw new IOException("Refusing to read " + file + ": " + permissionProblem
                                  + ". It holds live session tokens; fix it with: chmod 600 " + file);
        Properties properties = new Properties();
        try (var in = Files.newInputStream(file)) {
            properties.load(in);
        }
        return migrateLegacyKeys(properties);
    }

    /**
     * Reads a file written before slots existed as the {@code default} slot.
     *
     * <p>An operator upgrading mid-session keeps the session they are in the middle of. The migration happens
     * in memory on every read and is made permanent by the next write, so there is no moment where the file
     * is half one shape and half the other.
     */
    private static Properties migrateLegacyKeys(Properties properties) {
        String legacyToken = properties.getProperty(TOKEN_KEY);
        if (legacyToken == null)
            return properties;
        for (String field : ENTRY_KEYS) {
            String value = (String) properties.remove(field);
            if (value != null && properties.getProperty(DEFAULT_SLOT + "." + field) == null)
                properties.setProperty(DEFAULT_SLOT + "." + field, value);
        }
        if (properties.getProperty(CURRENT_KEY) == null)
            properties.setProperty(CURRENT_KEY, DEFAULT_SLOT);
        return properties;
    }

    private void write(Properties properties) throws IOException {
        refuseSymbolicLink();
        Files.createDirectories(file.getParent());
        // Created with the mode already set rather than set afterwards: between a default-mode create and a
        // chmod there is a window in which the tokens are world-readable, and a window is all a credential needs.
        if (!Files.exists(file))
            Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        restrictPermissions();
        StringBuilder text = new StringBuilder();
        text.append("# Written by the read-scope CLI. LIVE SESSION TOKENS: treat as credentials.\n");
        text.append("# One '<slot>.' group per identity; 'current' names the one commands present.\n");
        text.append("# Each token expires ").append(TTL_MILLIS / 60000)
            .append(" minutes after its storedAt; delete them with the tool's 'signout'.\n");
        text.append("# A group with 'expiredAt' and no token is a REMEMBERED SIGN-IN: a name to offer,\n");
        text.append("# no credential. Forgotten ").append(REMEMBERED_MILLIS / 86400000)
            .append(" days after that, or at once by signing it out.\n");
        String current = properties.getProperty(CURRENT_KEY);
        if (current != null)
            text.append(CURRENT_KEY).append('=').append(current).append('\n');
        for (String slot : slotNames(properties)) {
            text.append('\n');
            for (String field : SLOT_KEYS) {
                String value = properties.getProperty(slot + "." + field);
                if (value != null)
                    text.append(slot).append('.').append(field).append('=').append(value).append('\n');
            }
        }
        // WRITTEN BESIDE AND MOVED ONTO, not truncated in place. A truncate-then-write is two states and
        // a window between them: a process that dies in that window leaves a file holding some of the
        // slots, or none, and what it lost was sessions. The replacement is one step as far as any reader
        // is concerned — and the temp file is created owner-only BEFORE it holds anything, so the mode is
        // never a thing that has to catch up with the content.
        Path pending = file.resolveSibling(
            file.getFileName() + ".writing." + ProcessHandle.current().pid());
        Files.deleteIfExists(pending);
        Files.createFile(pending, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        Files.write(pending, text.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        try {
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // Nothing here runs across filesystems, so this is a floor rather than a path anyone takes.
            Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING);
        }
        restrictPermissions();
    }

    /**
     * Every slot, in name order: one holding a token, or one marked as remembered.
     *
     * <p>Those two keys and no others. Keying on "has any field" instead would promote a half-written
     * group to a slot, and the reader that deletes a broken slot would never see it to delete it.
     */
    private static List<String> slotNames(Properties properties) {
        Set<String> names = new TreeSet<>();
        for (String key : properties.stringPropertyNames()) {
            int dot = key.lastIndexOf('.');
            if (dot <= 0)
                continue;
            String field = key.substring(dot + 1);
            if (TOKEN_KEY.equals(field) || EXPIRED_AT_KEY.equals(field))
                names.add(key.substring(0, dot));
        }
        return new ArrayList<>(names);
    }

    private static String currentSlotOf(Properties properties) {
        String current = properties.getProperty(CURRENT_KEY);
        return current == null || current.isBlank() ? DEFAULT_SLOT : current.trim();
    }

    private static Entry entryOf(Properties properties, String slot) {
        String token = properties.getProperty(slot + "." + TOKEN_KEY);
        long storedAt = parseLong(properties.getProperty(slot + "." + STORED_AT_KEY));
        if (token == null || token.isBlank() || storedAt <= 0)
            return null;
        return new Entry(token,
                         properties.getProperty(slot + "." + USERNAME_KEY),
                         Audience.ofOptionValue(properties.getProperty(slot + "." + AUDIENCE_KEY)),
                         properties.getProperty(slot + "." + SERVER_KEY),
                         storedAt,
                         "true".equals(properties.getProperty(slot + "." + RESTRICTED_READ_KEY)));
    }

    /**
     * The identity left in a slot whose token has gone, or null when there is nothing worth offering.
     *
     * <p>Needs the marker AND a username: the marker alone says the token was dropped on purpose, and the
     * username is the only part a picker can show. One without the other is a slot nobody can use, which
     * is a slot to sweep rather than to draw.
     */
    private static Identity rememberedOf(Properties properties, String slot) {
        if (parseLong(properties.getProperty(slot + "." + EXPIRED_AT_KEY)) <= 0)
            return null;
        String username = properties.getProperty(slot + "." + USERNAME_KEY);
        if (username == null || username.isBlank())
            return null;
        return new Identity(username,
                            Audience.ofOptionValue(properties.getProperty(slot + "." + AUDIENCE_KEY)),
                            properties.getProperty(slot + "." + SERVER_KEY),
                            parseLong(properties.getProperty(slot + "." + STORED_AT_KEY)));
    }

    /** Whether this slot's token was dropped on purpose, as against never having been written. */
    private static boolean isRemembered(Properties properties, String slot) {
        return parseLong(properties.getProperty(slot + "." + EXPIRED_AT_KEY)) > 0;
    }

    private static boolean hasAnyField(Properties properties, String slot) {
        for (String field : ENTRY_KEYS)
            if (properties.getProperty(slot + "." + field) != null)
                return true;
        return false;
    }

    private static void put(Properties properties, String slot, String field, String value) {
        if (value == null)
            properties.remove(slot + "." + field);
        else
            properties.setProperty(slot + "." + field, value);
    }

    private static void requireUsableName(String slot) {
        String problem = slotNameProblem(slot);
        if (problem != null)
            throw new IllegalArgumentException(problem);
    }

    /**
     * Refuses to read or write through a symbolic link at the cache path.
     *
     * <p>{@code Files.exists} follows links, so a link planted here would be left in place, the mode would be
     * applied to whatever it points at, and the tokens would be written through it. Reaching that state needs
     * write access to this directory — which is the operator's own — so this is a floor rather than a
     * boundary. It is here because the file holds bearer credentials and the check costs one line: a
     * credential file should be the file it claims to be.
     */
    private void refuseSymbolicLink() throws IOException {
        if (Files.isSymbolicLink(file))
            throw new IOException("Refusing to use " + file + ": it is a symbolic link, and this file holds"
                                  + " live session tokens. Remove the link; the tool creates the file itself.");
    }

    private void restrictPermissions() throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view != null)
            view.setPermissions(OWNER_ONLY);
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0 : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
