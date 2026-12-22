package dev.sushrut.loglens;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogLensTest {

    @Test
    void versionFlagAcceptsLowerAndUpperV() {
        assertTrue(new CommandLine(new LogLens()).parseArgs("-v").isVersionHelpRequested());
        assertTrue(new CommandLine(new LogLens()).parseArgs("-V").isVersionHelpRequested());
        assertTrue(new CommandLine(new LogLens()).parseArgs("--version").isVersionHelpRequested());
    }

    @Test
    void helpFlagStillWorks() {
        assertTrue(new CommandLine(new LogLens()).parseArgs("-h").isUsageHelpRequested());
        assertTrue(new CommandLine(new LogLens()).parseArgs("--help").isUsageHelpRequested());
    }

    @Test
    void colourExplicitFlagsWin() {
        assertTrue(Ansi.resolve(Boolean.TRUE).enabled());
        assertFalse(Ansi.resolve(Boolean.FALSE).enabled());
    }

    @Test
    void colourDefaultsOnUnlessNoColorSet() {
        // No --color/--no-color: on by default, off only when NO_COLOR is present.
        assertEquals(System.getenv("NO_COLOR") == null, Ansi.resolve(null).enabled());
    }

    @Test
    void versionComesFromTheBuild() throws Exception {
        String v = new VersionProvider().getVersion()[0];
        assertTrue(v.startsWith("loglens "), v);
        assertTrue(v.matches("loglens \\d+\\.\\d+.*"), v);   // e.g. "loglens 0.2.3"
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @ResourceLock(Resources.SYSTEM_OUT)
    void statsOrdersProblemsByFirstSeenOnlyWhenRequested(boolean sortFirstSeen, @TempDir Path tempDir)
            throws IOException {
        Path log = Files.writeString(tempDir.resolve("incident.log"), """
            {"timestamp":"2026-08-15T09:01:00Z","level":"error","message":"upstream refused"}
            {"timestamp":"2026-08-15T09:00:01Z","level":"warn","message":"disk pressure"}
            {"timestamp":"2026-08-15T09:02:00Z","level":"error","message":"upstream refused"}
            """);
        var args = new ArrayList<>(List.of("--stats", "--quiet", "--no-color", log.toString()));
        if (sortFirstSeen) args.add("--sort-first-seen");

        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        int exitCode;
        try (var captured = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setOut(captured);
            exitCode = new CommandLine(new LogLens()).execute(args.toArray(String[]::new));
        } finally {
            System.setOut(original);
        }

        String summary = output.toString(StandardCharsets.UTF_8);
        assertEquals(0, exitCode, summary);
        List<String> problems = summary.lines()
            .map(String::strip)
            .filter(row -> row.matches("\\d+× .*"))
            .toList();
        String recurring = "2× ERROR  upstream refused  09:01:00 → 09:02:00";
        String earlier = "1× WARN   disk pressure  09:00:01";
        assertEquals(sortFirstSeen ? List.of(earlier, recurring) : List.of(recurring, earlier), problems, summary);
    }
}
