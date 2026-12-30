package dev.webfx.stack.db.query;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Tables and columns a CLIENT's query may never touch, whatever it selects, filters or joins on.
 *
 * <h3>Why names at the SQL level</h3>
 *
 * <p>Matched against the table and column names the query compiler actually emits, not against the words in
 * the query. A DQL statement can reach a column without naming its table — {@code person.frontendAccount.password}
 * reads a password from a query rooted at {@code Document} — and can touch one without selecting it, in a
 * {@code where} clause that lets a client test guesses one row at a time. What reaches SQL is the only thing
 * that cannot be rephrased, so that is what is checked. See the inspector that enforces this.
 *
 * <h3>What belongs here</h3>
 *
 * <p>Secrets whose disclosure is a way in, not merely a leak: sign-in tokens and codes, password hashes, reset
 * tokens. This is not the place for ordinary personal data, which needs a real read-authorisation model rather
 * than a list — a list long enough to cover it would be a policy nobody could review.
 *
 * <h3>The one rule the declarations obey</h3>
 *
 * <p><b>A later declaration may only make a column STRICTER. Anything that would loosen it throws at boot.</b>
 * The order of strictness is: a denied table, then a denied column, then a capability column (testable, never
 * readable), then a STAFF-ONLY column (readable by the back office, by no other client), then a watch (reported,
 * never refused), then nothing. Declaring a column at a stricter level
 * supersedes whatever it held before, silently, because that is what the earlier declaration was leading to —
 * a watch exists precisely to become a deny. Declaring it at a looser level throws, because that is somebody
 * restoring a rule and leaving its replacement behind.
 *
 * <p>This was not true until 2026-12-03, and it failed in both directions in a single day. Three deny forms
 * superseded no watch at all, so a column sat denied AND watched and the watch reported reads the enforcing
 * pass had refused. Worse, {@code denyColumn} did not supersede a CAPABILITY: since the reader asks
 * {@link #isCapabilityColumn} first, a capability declared before an outright deny won, and the column that
 * somebody had just denied stayed merely testable. Every pairing is now pinned by
 * {@code scripts/checks/client-read-guard}, in both orders.
 *
 * <p>Plain collections and copy-on-write rather than concurrent ones, because this class is compiled into the
 * browser as well (the query endpoints that consult it are registered in the GWT entry point) and only the
 * JRE that GWT emulates is available. Entries are added at boot and read on every client query, which is the
 * access pattern copy-on-write suits anyway.
 *
 * @author Claude Code
 */
public final class ClientReadDenyList {

    private static volatile Set<String> deniedTables = Collections.emptySet();
    /** "table.column", lower-cased. */
    private static volatile Set<String> deniedColumns = Collections.emptySet();
    /** "table.column", lower-cased — testable by equality, never readable. See denyColumnExceptEqualityMatch. */
    private static volatile Set<String> capabilityColumns = Collections.emptySet();
    /** "table.column", lower-cased — WATCHED, never refused. See observeColumnExceptEqualityMatch. */
    private static volatile Set<String> observedCapabilityColumns = Collections.emptySet();
    /** "table.column", lower-cased — WATCHED flat, never refused and with no equality exception. See observeColumn. */
    private static volatile Set<String> observedColumns = Collections.emptySet();
    /** "table.column", lower-cased — readable by staff, by no other client. See denyColumnOutsideStaff. */
    private static volatile Set<String> staffOnlyColumns = Collections.emptySet();
    /** "table.column", lower-cased — the staff-only rule WATCHED: reported when a non-staff client reads it. */
    private static volatile Set<String> observedStaffOnlyColumns = Collections.emptySet();
    /** Function names, as registered: the only ones a client's own statement may call. See allowClientFunctions. */
    private static volatile Set<String> clientFunctions = Collections.emptySet();
    /** Whether the caller on this thread is staff. Null until the application says: then nobody is. */
    private static volatile BooleanSupplier staffCallerTest;
    /** Bumped on every change, so anything that caches a verdict can tell when it went stale. */
    private static volatile int version;

    private ClientReadDenyList() {}

    /** Denies every column of this table to client queries — for tables that are nothing but secrets. */
    public static synchronized void denyTable(String sqlTableName) {
        Set<String> next = new HashSet<>(deniedTables);
        if (next.add(normalise(sqlTableName))) {
            deniedTables = Collections.unmodifiableSet(next);
            version++;
        }
        // Supersedes every watch AND every capability declared on a column of this table. A table deny is
        // the strictest rule there is, so nothing of this table's may survive beside it: a watch would
        // report reads that never happened, and a capability entry would claim a column of a denied table
        // is still testable.
        supersedeColumnsOf(sqlTableName);
    }

    /**
     * A column a client may TEST but never READ — the shape a capability token needs.
     *
     * <h3>Why a third category, and not simply a denial</h3>
     *
     * <p>A capability token is a secret the holder is supposed to present. An invitation link, a volunteer's
     * proposed dates, an arrival confirmation: the page is reached by whoever holds the link, and the server
     * finds the row by the token in it. So the column cannot be denied outright — the feature IS looking a row
     * up by it — and it cannot be left readable either, because <b>the way a capability like this is defeated is
     * not by guessing one but by asking for all of them.</b> {@code select token from Invitation} returns every
     * live token, and the tokens are random precisely so that nobody has to guess.
     *
     * <p>So: comparing it for equality against a bound parameter is allowed — as many times in one statement as
     * the caller likes, which is guessing at whatever rate the transport allows and is worth nothing against a
     * random token — and everything else is refused —
     * selecting it, ordering by it, testing it with {@code like} or a range, grouping on it. What that leaves a
     * caller is one bit per request, "does this exact token exist", which is what presenting a capability
     * legitimately tells you and is worth nothing against a random one.
     *
     * <p><b>The check is fail-closed on anything it does not recognise</b>, which is what makes a rule this
     * specific safe to state: a statement naming one of these columns in a construct the check cannot read is
     * refused rather than guessed at. The population of such statements is tiny and known, so a false refusal
     * shows up at once rather than lurking.
     */
    public static synchronized void denyColumnExceptEqualityMatch(String sqlTableName, String sqlColumnName) {
        // Declaring a column both ways would SILENTLY WEAKEN it: the reader asks isCapabilityColumn first, so
        // the testable rule would win and the absolute denial beside it would never fire. Refused at boot, where
        // it is one stack trace, rather than discovered later as a column everyone believed was unreadable.
        if (deniedColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName))
            || isTableDenied(sqlTableName))
            throw new IllegalStateException(
                "A column already denied to clients cannot also be declared testable: " + sqlTableName);
        Set<String> next = new HashSet<>(capabilityColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            capabilityColumns = Collections.unmodifiableSet(next);
            version++;
        }
        // Testable-only by everyone is stricter than readable by staff, so it supersedes a staff-only entry.
        dropStaffOnly(sqlTableName, sqlColumnName);
        // Enforcing SUPERSEDES watching, so the two sets cannot both hold a column whichever order they are
        // declared in. Watching what is already refused reports a read that never happened, and the watch's
        // whole purpose is a count somebody will act on. Silent rather than a throw in this direction, because
        // a deny arriving after a watch is the INTENDED end state — it is the restoration this was built for.
        dropObserved(sqlTableName, sqlColumnName);
    }

    /**
     * Removes a column from BOTH watch sets, because an enforced rule supersedes either kind of watch.
     *
     * <p>It cleared only the capability set until 2026-12-03, which made this half a function and left the
     * flat watch standing beside a deny — the exact condition every comment in this class says must not
     * exist. The asymmetry it produced was worse than the omission: a watch declared AFTER a deny throws,
     * loudly, at boot; a deny declared after a watch was accepted in silence. The direction that was
     * refused is the one that means somebody made a mistake; the direction that was accepted is the
     * INTENDED end state of every watch, which is how it stayed unnoticed.
     */
    /**
     * Removes a column's CAPABILITY entry, so an outright deny beside it is the rule that applies.
     *
     * <p>Only ever called from a deny that is stricter than the capability it drops. The looser direction —
     * a capability declared after a deny — throws instead, and must keep throwing: dropping the deny there
     * would be this class silently widening what a client may read, which is the one thing it exists to
     * prevent.
     */
    private static void dropCapability(String sqlTableName, String sqlColumnName) {
        String key = normalise(sqlTableName) + "." + normalise(sqlColumnName);
        if (capabilityColumns.contains(key)) {
            Set<String> next = new HashSet<>(capabilityColumns);
            next.remove(key);
            capabilityColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    private static void dropObserved(String sqlTableName, String sqlColumnName) {
        dropObservedKey(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    private static void dropObservedKey(String key) {
        if (observedCapabilityColumns.contains(key)) {
            Set<String> next = new HashSet<>(observedCapabilityColumns);
            next.remove(key);
            observedCapabilityColumns = Collections.unmodifiableSet(next);
            version++;
        }
        if (observedColumns.contains(key)) {
            Set<String> next = new HashSet<>(observedColumns);
            next.remove(key);
            observedColumns = Collections.unmodifiableSet(next);
            version++;
        }
        if (observedStaffOnlyColumns.contains(key)) {
            Set<String> next = new HashSet<>(observedStaffOnlyColumns);
            next.remove(key);
            observedStaffOnlyColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /** Removes a column's STAFF-ONLY entry, for a deny that is stricter: a column no client may read at all. */
    private static void dropStaffOnly(String sqlTableName, String sqlColumnName) {
        String key = normalise(sqlTableName) + "." + normalise(sqlColumnName);
        if (staffOnlyColumns.contains(key)) {
            Set<String> next = new HashSet<>(staffOnlyColumns);
            next.remove(key);
            staffOnlyColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /**
     * Everything this table's columns held short of a table deny — both watches and any capability — for
     * {@link #denyTable}, which supersedes them all at once.
     */
    private static void supersedeColumnsOf(String sqlTableName) {
        String prefix = normalise(sqlTableName) + ".";
        Set<String> testable = withoutPrefix(capabilityColumns, prefix);
        if (testable != capabilityColumns) {
            capabilityColumns = testable;
            version++;
        }
        Set<String> watchedAsCapability = withoutPrefix(observedCapabilityColumns, prefix);
        if (watchedAsCapability != observedCapabilityColumns) {
            observedCapabilityColumns = watchedAsCapability;
            version++;
        }
        Set<String> flat = withoutPrefix(observedColumns, prefix);
        if (flat != observedColumns) {
            observedColumns = flat;
            version++;
        }
        Set<String> staff = withoutPrefix(staffOnlyColumns, prefix);
        if (staff != staffOnlyColumns) {
            staffOnlyColumns = staff;
            version++;
        }
        Set<String> watchedStaff = withoutPrefix(observedStaffOnlyColumns, prefix);
        if (watchedStaff != observedStaffOnlyColumns) {
            observedStaffOnlyColumns = watchedStaff;
            version++;
        }
    }

    /** A copy without the keys under this prefix, or the very same set when there are none to drop. */
    private static Set<String> withoutPrefix(Set<String> set, String prefix) {
        Set<String> next = new HashSet<>();
        for (String key : set)
            if (!key.startsWith(prefix))
                next.add(key);
        return next.size() == set.size() ? set : Collections.unmodifiableSet(next);
    }

    /** Whether this column is a capability token: testable by equality, never readable. */
    public static boolean isCapabilityColumn(String sqlTableName, String sqlColumnName) {
        return sqlTableName != null && sqlColumnName != null
               && capabilityColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    /**
     * The same rule as {@link #denyColumnExceptEqualityMatch}, WATCHED rather than enforced: a client that
     * reads this column is reported and served.
     *
     * <h3>What this is for, which is a question the enforced rule cannot answer</h3>
     *
     * <p>Turning the enforced rule on breaks every client still sending the old statement, and we found that
     * out the expensive way — {@code invitation.token} refused real invitees for fifteen hours, each one told
     * their invitation was invalid, because an emailed link is a FIRST page load served from a cached shell.
     * The rule was paused to let the bundles age out.
     *
     * <p>Pausing it also removed the only instrument. The refusal WAS the detection, so with the rule off
     * there is no way to tell whether the stale clients have gone, and switching it back on to find out costs
     * another round of broken invitations. That is a guess dressed as a date.
     *
     * <p>So: declare the column here instead, learn the answer for free, and restore the enforced rule when
     * the count has been zero long enough to mean something. <b>This can refuse nothing</b> — it is evaluated
     * on the observation path, which the registry's own contract keeps separate from the verdict, and it is
     * consulted by a reader that denies nothing at all.
     */
    public static synchronized void observeColumnExceptEqualityMatch(String sqlTableName, String sqlColumnName) {
        // Both at once is a mistake worth catching at boot: the enforced rule already refuses and logs, so an
        // observation beside it reports a read that never happened. It usually means a pause was restored and
        // the watch left behind.
        if (isCapabilityColumn(sqlTableName, sqlColumnName) || isColumnDenied(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column already denied to clients cannot also be merely observed: " + sqlTableName);
        if (isObservedColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column cannot be watched both flat and as a capability token: " + sqlTableName);
        refuseWatchBesideStaffRule(sqlTableName, sqlColumnName);
        Set<String> next = new HashSet<>(observedCapabilityColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            observedCapabilityColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /** Whether this column is being WATCHED as a capability token — reported when read, never refused. */
    public static boolean isObservedCapabilityColumn(String sqlTableName, String sqlColumnName) {
        return sqlTableName != null && sqlColumnName != null
               && observedCapabilityColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    /** True when nothing is being watched, so the observation pass has nothing to look for and is skipped. */
    public static boolean hasNoObservedColumns() {
        return observedCapabilityColumns.isEmpty() && observedColumns.isEmpty() && observedStaffOnlyColumns.isEmpty();
    }

    /**
     * Watches a column that will be denied FLAT — reported when a client reads it, and served.
     *
     * <p>The twin of {@link #observeColumnExceptEqualityMatch}, for the other kind of secret. That one is for a
     * capability token, where looking a row up BY the value is the legitimate use and only READING it is the
     * leak, so its watch reports everything the equality walk cannot account for. This one is for a secret with
     * no legitimate use from a client at all — an API key, where an equality test would itself be a
     * per-character oracle — so every appearance is a read and there is nothing to except.
     *
     * <h3>Why it exists, which is a gap found by falling into it</h3>
     *
     * <p>{@code invitation.token} was restored on evidence: paused, watched, and denied again once the count had
     * been zero for a day. {@code organization.bunny_api_key} was denied on 2026-10-30 with no evidence at all,
     * because a flat-denied column had no watch — the list could deny it or say nothing, and the only way to
     * find out whether a client still read it was to deny it and wait for a complaint. That is the guess dressed
     * as a date the capability watch was written to avoid, and it applied just as much here.
     *
     * <p><b>Counted separately from the capability watch, and that is not tidiness.</b> The enforcing walk
     * reconciles a hit count against the equality tests it can point at, so a flat hit mixed into that count
     * would be read as an unaccounted-for capability read — or worse, excused by an equality test somewhere
     * else in the same statement. Different question, different tally.
     */
    public static synchronized void observeColumn(String sqlTableName, String sqlColumnName) {
        // Same boot-time guard as the capability watch, for the same reason: the enforced rule already refuses
        // and logs, so an observation beside it reports a read that never happened. This is the error that
        // aborted a deploy on 2026-10-30 when a restored deny was left beside its watch.
        if (isColumnDenied(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column already denied to clients cannot also be merely observed: " + sqlTableName);
        if (isObservedCapabilityColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column cannot be watched both flat and as a capability token: " + sqlTableName);
        refuseWatchBesideStaffRule(sqlTableName, sqlColumnName);
        Set<String> next = new HashSet<>(observedColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            observedColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /** Whether this column is being WATCHED flat — reported on any read, never refused, no equality exception. */
    public static boolean isObservedColumn(String sqlTableName, String sqlColumnName) {
        return sqlTableName != null && sqlColumnName != null
               && observedColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    /** Denies one column to client queries, leaving the rest of its table readable. */
    public static synchronized void denyColumn(String sqlTableName, String sqlColumnName) {
        Set<String> next = new HashSet<>(deniedColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            deniedColumns = Collections.unmodifiableSet(next);
            version++;
        }
        // Supersedes a CAPABILITY on the same column, which until 2026-12-03 it did not — and that was the
        // one direction in this class that silently made a column LOOSER instead of stricter. The reader
        // asks isCapabilityColumn FIRST and returns the column when it answers true, so a capability
        // declared before an outright deny won: the column stayed merely testable and the deny beside it
        // never fired. The comment on denyColumnExceptEqualityMatch has warned about exactly this since it
        // was written, and guards only the opposite order, where a capability arriving after a deny throws.
        // Proven by probe before being fixed, and pinned by scripts/checks/client-read-guard.
        dropCapability(sqlTableName, sqlColumnName);
        // And a STAFF-ONLY entry: denied to every client is stricter than denied to all but staff.
        dropStaffOnly(sqlTableName, sqlColumnName);
        // Supersedes a watch on the same column rather than standing beside it. SILENT, not a throw, for
        // the reason denyColumnExceptEqualityMatch gives: a deny arriving after a watch is what the watch
        // was declared FOR. The watch's own instruction ("deny it INSTEAD of this line") is now enforced by
        // the code rather than by whoever reads the comment — and that comment claimed, until 2026-12-03,
        // that declaring both would throw at boot. It did not: this method had no guard whatsoever, so the
        // column stayed denied AND watched, and the watch went on reporting reads the enforcing pass had
        // refused. That number is what somebody reads to decide whether the deny can stay.
        dropObserved(sqlTableName, sqlColumnName);
    }

    public static boolean isTableDenied(String sqlTableName) {
        return sqlTableName != null && deniedTables.contains(normalise(sqlTableName));
    }

    /**
     * Whether a client may read this column at all.
     *
     * <p>True for a capability column too, deliberately: a consumer that has not learned about the third
     * category should refuse one rather than hand it over. The one place that knows better asks
     * {@link #isCapabilityColumn} FIRST, and it is the only place that may.
     */
    public static boolean isColumnDenied(String sqlTableName, String sqlColumnName) {
        if (sqlTableName == null || sqlColumnName == null)
            return false;
        return isTableDenied(sqlTableName)
               || deniedColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName))
               || isCapabilityColumn(sqlTableName, sqlColumnName);
    }

    /**
     * True when nothing has been declared secret, so there is nothing for an inspector to enforce.
     *
     * <p>Watched columns are deliberately NOT counted. They enforce nothing, and a deployment that only
     * watches must not thereby switch the enforcement path on — that would turn an observation into the
     * fail-closed refusal it exists to avoid.
     */
    public static boolean isEmpty() {
        return deniedTables.isEmpty() && deniedColumns.isEmpty() && capabilityColumns.isEmpty()
               && staffOnlyColumns.isEmpty();
    }

    public static int version() {
        return version;
    }

    // ── Staff-only columns ─────────────────────────────────────────────────────────────────────────────────

    /**
     * Tells this list who counts as staff: asked on the endpoint thread, while the caller is still on it.
     *
     * <p>Registered by the application because the framework has no notion of a back office, the reason
     * {@code ClientScopeToken.Resolver} gives. <b>Until one is registered nobody is staff</b>, so a staff-only
     * column is refused to every client: the direction that breaks a back-office screen rather than the one
     * that hands a note to a member. A test that throws answers "not staff" for the same reason.
     */
    public static void registerStaffCallerTest(BooleanSupplier test) {
        staffCallerTest = test;
        version++;
    }

    /** Whether the client on this thread is staff — see {@link #registerStaffCallerTest}. */
    public static boolean isStaffCaller() {
        BooleanSupplier test = staffCallerTest;
        if (test == null)
            return false;
        try {
            return test.getAsBoolean();
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * A column the back office reads and no other client may: a member, a guest and a caller with no session
     * are refused any statement that reaches it, however phrased, exactly as for {@link #denyColumn}.
     *
     * <h3>What this is for</h3>
     *
     * <p>Staff notes. A {@code comment} on a booking, a booking line or a payment is written by staff — or by a
     * booker as a request that only staff read back — and free text is assumed to carry special-category data
     * whatever its label. The front office has no screen that reads one, and a row rule does not help: the
     * rule decides WHICH rows a member sees, and a member legitimately sees their own booking line, and their
     * room-mate's, with its comment on it. Hiding the column is the rule that matches the data.
     *
     * <p>Not secret in the sense of the rest of this class — disclosing a comment is a leak, not a way in — so
     * it ranks below the capability rule: a stricter declaration on the same column supersedes this one, and
     * this one supersedes a watch. Declaring it on a column already denied to every client throws, because
     * that would be somebody loosening a deny.
     */
    public static synchronized void denyColumnOutsideStaff(String sqlTableName, String sqlColumnName) {
        if (isColumnDenied(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column already denied to every client cannot be opened to staff here: " + sqlTableName);
        Set<String> next = new HashSet<>(staffOnlyColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            staffOnlyColumns = Collections.unmodifiableSet(next);
            version++;
        }
        dropObserved(sqlTableName, sqlColumnName);
    }

    /** Whether this column is readable by staff only. */
    public static boolean isStaffOnlyColumn(String sqlTableName, String sqlColumnName) {
        return sqlTableName != null && sqlColumnName != null
               && staffOnlyColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    /**
     * The staff-only rule WATCHED: a non-staff client that reads this column is reported and served. How the
     * deny is decided for a column some screen might still read — see {@link #observeColumn}.
     */
    public static synchronized void observeColumnOutsideStaff(String sqlTableName, String sqlColumnName) {
        if (isColumnDenied(sqlTableName, sqlColumnName) || isStaffOnlyColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column already denied to clients cannot also be merely observed: " + sqlTableName);
        if (isObservedColumn(sqlTableName, sqlColumnName) || isObservedCapabilityColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException("A column cannot be watched under two rules: " + sqlTableName);
        Set<String> next = new HashSet<>(observedStaffOnlyColumns);
        if (next.add(normalise(sqlTableName) + "." + normalise(sqlColumnName))) {
            observedStaffOnlyColumns = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /** Whether the staff-only rule is WATCHED on this column. */
    public static boolean isObservedStaffOnlyColumn(String sqlTableName, String sqlColumnName) {
        return sqlTableName != null && sqlColumnName != null
               && observedStaffOnlyColumns.contains(normalise(sqlTableName) + "." + normalise(sqlColumnName));
    }

    /** A watch is looser than the staff-only rule, so declaring one beside it is somebody loosening it. */
    private static void refuseWatchBesideStaffRule(String sqlTableName, String sqlColumnName) {
        if (isStaffOnlyColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException(
                "A column already denied to clients cannot also be merely observed: " + sqlTableName);
        if (isObservedStaffOnlyColumn(sqlTableName, sqlColumnName))
            throw new IllegalStateException("A column cannot be watched under two rules: " + sqlTableName);
    }

    /**
     * Lower-cased and stripped of quoting and schema, because the compiler may emit {@code public."MagicLink"}
     * where the list says {@code magic_link}. A mismatch here fails OPEN — the secret stays readable — so the
     * comparison is made as forgiving as the names allow.
     */
    // ── Functions a client may call ────────────────────────────────────────────────────────────────────────

    /**
     * Lets a client's own statement call these functions. <b>Every other function is refused to a client</b>,
     * including one registered tomorrow: a function is a name the database runs, and what it reads there is
     * visible to nothing in this class - no table is named, no column is emitted. So this one is an allow-list,
     * where everything above is a deny list, and until an application declares it no client may call any
     * function at all. That breaks every {@code count(...)} on a server that forgot to declare, which is loud;
     * the other default answers a caller with no session, which is not.
     *
     * <p><b>Where that holds:</b> on a server that has declared at least one denied table or column. An
     * application that declares nothing at all has no client guard, for functions as for columns - the
     * inspector is skipped while {@link #isEmpty()}, and this list does not change that.
     *
     * <p>What belongs here is a function that reads nothing but its own arguments. {@code interpret_brackets}
     * is the one that does not, and the reason this exists: see {@code ModelDefinedParsing}. A call the domain
     * model wrote - a field defined over a function - is not judged against this list.
     *
     * <p>Names as registered with the DQL parser, exactly: it is case-sensitive and so is this.
     */
    public static synchronized void allowClientFunctions(String... functionNames) {
        Set<String> next = new HashSet<>(clientFunctions);
        boolean changed = false;
        for (String name : functionNames)
            changed |= name != null && next.add(name);
        if (changed) {
            clientFunctions = Collections.unmodifiableSet(next);
            version++;
        }
    }

    /** Whether a client's own statement may call this function - see {@link #allowClientFunctions}. */
    public static boolean isClientFunctionAllowed(String functionName) {
        return functionName != null && clientFunctions.contains(functionName);
    }

    /** The declared list, for a check that pins it against what is registered. */
    public static Set<String> clientFunctions() {
        return clientFunctions;
    }

    private static String normalise(String name) {
        String n = name.trim().toLowerCase();
        int dot = n.lastIndexOf('.');
        if (dot >= 0)
            n = n.substring(dot + 1);
        return n.replace("\"", "");
    }
}
