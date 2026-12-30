package io.github.watchmanla.read;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.List;
import java.util.regex.Pattern;

/** Expands a path or glob such as {@code /var/log/app/*.log} into the files it currently matches. */
public final class FilePaths {
    private static final Pattern WILDCARD = Pattern.compile("[*?\\[{]");
    private static final Pattern COMPRESSED = Pattern.compile("(?i).*\\.(gz|zip|bz2|xz|zst)$");

    public static List<Path> resolve(String spec) throws IOException {
        String s = spec.strip();
        if (s.startsWith("~/")) s = System.getProperty("user.home") + s.substring(1);
        var wild = WILDCARD.matcher(s);
        if (!wild.find()) {
            Path p = Path.of(s).toAbsolutePath().normalize();
            return Files.isRegularFile(p) ? List.of(p) : List.of();
        }
        int slash = Math.max(s.lastIndexOf('/', wild.start()), s.lastIndexOf('\\', wild.start()));
        Path root = Path.of(slash <= 0 ? (slash == 0 ? "/" : "") : s.substring(0, slash)).toAbsolutePath().normalize();
        String rest = s.substring(slash + 1).replace('\\', '/');
        if (!Files.isDirectory(root)) return List.of();
        int depth = rest.contains("**") ? 10 : (int) rest.chars().filter(c -> c == '/').count() + 1;
        PathMatcher matcher = root.getFileSystem().getPathMatcher("glob:" + rest);
        try (var walk = Files.walk(root, depth, FileVisitOption.FOLLOW_LINKS)) {
            return walk.filter(p -> !p.equals(root) && matcher.matches(root.relativize(p)))
                    .filter(p -> !COMPRESSED.matcher(p.toString()).matches())
                    .filter(Files::isRegularFile).sorted().toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private FilePaths() {}
}
