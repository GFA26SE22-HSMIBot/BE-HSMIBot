package com.hsmibot.support;

import org.flywaydb.core.api.MigrationVersion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The migration chain as this repository actually packages it.
 *
 * <p>Migration tests used to pin the head of the chain as a literal ("39", "55", "59"). Every one of
 * them turned into a false failure the next time a migration was added, which hides real breakage
 * behind noise. Asserting against this instead keeps the same strength -- the chain must still reach
 * its head and validate -- without going stale.
 *
 * <p>Versions are parsed by Flyway itself, so dotted versions such as V17.1 order correctly instead
 * of throwing when a filename is read as an integer.
 */
public final class RepositoryMigrations {
    public static final Path DIRECTORY = Path.of("src/main/resources/db/migration");

    private RepositoryMigrations() {}

    /** The Flyway version of a packaged script, parsed the way Flyway parses it. */
    public static MigrationVersion versionOf(Path script) {
        String name = script.getFileName().toString();
        return MigrationVersion.fromVersion(name.substring(1, name.indexOf("__")));
    }

    /** Every packaged version in Flyway order, V17.1 included. */
    public static List<MigrationVersion> versions() {
        try (var files = Files.list(DIRECTORY)) {
            return files.map(RepositoryMigrations::versionOf).sorted().toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** The newest packaged version, exactly as Flyway reports it on a fully migrated schema. */
    public static String head() {
        var versions = versions();
        return versions.get(versions.size() - 1).getVersion();
    }
}
