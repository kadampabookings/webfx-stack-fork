package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The servers this tool has actually reached, so nobody retypes one.
 *
 * <h3>What it holds, and why that is not sensitive</h3>
 *
 * <p>Hostnames an operator typed and connected to. No credential, no session, no personal data — which is
 * why it is a plain readable file and not a mode-600 one like the session cache beside it. Saying so
 * explicitly matters: a file in {@code conf/} looks like a secret by association, and the next person to
 * read this should know the difference rather than guess it.
 *
 * <h3>Remembered on SUCCESS, not on entry</h3>
 *
 * <p>Only a server that answered is written down. A list that also kept every typo would need pruning by
 * hand, and the whole point is to offer a short list worth clicking.
 *
 * @author Claude Code
 */
public final class ServerHistory {

    /** How many to keep: enough for staging, local and production, with room for a one-off or two. */
    private static final int LIMIT = 8;

    public static final String FILE_NAME = "kbs-cli-servers.txt";

    private final Path file;

    public ServerHistory(Path confDirectory) {
        this.file = confDirectory.resolve(FILE_NAME);
    }

    public Path file() {
        return file;
    }

    /** Most recently used first, never null, never throwing — an unreadable list is an empty one. */
    public List<String> load() {
        try {
            if (!Files.exists(file))
                return List.of();
            List<String> servers = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && ServerEndpoint.parse(trimmed) != null)
                    servers.add(trimmed);
            }
            return servers;
        } catch (IOException | RuntimeException e) {
            // A list of hostnames is a convenience. Failing a run over one would be the wrong trade.
            return List.of();
        }
    }

    /**
     * Puts one at the front, keeping the rest in order and dropping the oldest beyond the limit.
     *
     * <p>Written through a temporary file and moved into place, because two front ends share {@code conf/}
     * and a half-written list read by the other one would offer a truncated hostname as something to click.
     */
    public void remember(String server) {
        ServerEndpoint endpoint = ServerEndpoint.parse(server);
        if (endpoint == null)
            return;
        String canonical = endpoint.describe();
        LinkedHashSet<String> kept = new LinkedHashSet<>();
        kept.add(canonical);
        kept.addAll(load());
        List<String> ordered = new ArrayList<>(kept);
        if (ordered.size() > LIMIT)
            ordered = ordered.subList(0, LIMIT);
        try {
            // conf/ may not exist yet: this can be the first thing the window writes, before any session
            // has been cached there. Without this the very first server is silently not remembered — and
            // the catch below, which is right to swallow a failure, made that invisible.
            Files.createDirectories(file.getParent());
            Path pending = file.resolveSibling(FILE_NAME + ".writing." + ProcessHandle.current().pid());
            Files.write(pending, ordered, StandardCharsets.UTF_8);
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            // Same trade as load(): not being able to remember a hostname is not worth failing anything.
        }
    }
}
