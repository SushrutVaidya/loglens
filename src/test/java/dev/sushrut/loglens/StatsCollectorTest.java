package dev.sushrut.loglens;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsCollectorTest {

    private final LogParser parser = new LogParser(null);

    @Test
    @DisplayName("error peak and time range work for timestamps without a 'T' (log4j, syslog)")
    void peakMinuteForNonIsoTimestamps() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("2026-08-15 09:00:49,306 ERROR org.apache.hadoop.X: boom"));
        stats.add(parser.parse("2026-08-15 09:00:51,306 ERROR org.apache.hadoop.X: boom"));
        stats.add(parser.parse("2026-08-15 09:05:01,306 INFO org.apache.hadoop.X: fine"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("errors peaked at 09:00"), out);
        assertTrue(out.contains("09:00:49 → 09:05:01"), out);
    }

    @Test
    @DisplayName("journald lines are grouped by their ident")
    void syslogSources() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("2026-11-24T10:22:01+0530 h dockerd[1]: level=error msg=\"x\""));
        stats.add(parser.parse("2026-11-24T10:22:02+0530 h sshd[2]: Accepted publickey"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("dockerd") && out.contains("sshd"), out);
    }

    @Test
    @DisplayName("problems with equal counts ordered by level severity then first-seen")
    void problemsTieBreakByLevelThenFirstSeen() {
        StatsCollector stats = new StatsCollector();

        // Insert in order: WARN first, then ERROR, then another ERROR
        // All have count=1. Expected order: ERROR (first ERROR), ERROR (second ERROR), WARN
        stats.add(parser.parse("2026-08-15 09:00:55,000 WARN  Watch died gracefully"));
        stats.add(parser.parse("2026-08-15 09:00:57,000 ERROR Failed to sync pod"));
        stats.add(parser.parse("2026-08-15 09:00:59,000 ERROR payment declined"));

        String out = stats.render(Ansi.resolve(false));

        // Extract the problem lines in order
        Pattern p = Pattern.compile("^\\s+(\\d+)×\\s+(ERROR|WARN)\\s+(.+)$", Pattern.MULTILINE);
        Matcher m = p.matcher(out);
        var problems = new java.util.ArrayList<String>();
        while (m.find()) {
            problems.add(m.group(2) + " " + stripWhen(m.group(3)));
        }

        // Expected: ERROR first (higher severity), then within ERROR by first-seen,
        // then WARN
        assertEquals(3, problems.size());
        assertEquals("ERROR Failed to sync pod", problems.get(0));
        assertEquals("ERROR payment declined", problems.get(1));
        assertEquals("WARN Watch died gracefully", problems.get(2));
    }

    @Test
    @DisplayName("problems with equal counts and same level ordered by first-seen")
    void problemsTieBreakSameLevelByFirstSeen() {
        StatsCollector stats = new StatsCollector();

        // Two ERRORs with count=1, inserted in specific order
        stats.add(parser.parse("2026-08-15 09:00:57,000 ERROR payment declined"));
        stats.add(parser.parse("2026-08-15 09:00:59,000 ERROR Failed to sync pod"));

        String out = stats.render(Ansi.resolve(false));

        Pattern p = Pattern.compile("^\\s+(\\d+)×\\s+(ERROR|WARN)\\s+(.+)$", Pattern.MULTILINE);
        Matcher m = p.matcher(out);
        var problems = new java.util.ArrayList<String>();
        while (m.find()) {
            problems.add(stripWhen(m.group(3)));
        }

        assertEquals(2, problems.size());
        // First-seen order: payment declined came first
        assertEquals("payment declined", problems.get(0));
        assertEquals("Failed to sync pod", problems.get(1));
    }

    @Test
    @DisplayName("sources with equal counts ordered by first-seen")
    void sourcesTieBreakByFirstSeen() {
        StatsCollector stats = new StatsCollector();

        // Two services with count=1, inserted in specific order using JSON (service extracted)
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:59Z\",\"level\":\"ERROR\",\"message\":\"payment declined\",\"service\":\"zeta\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:57Z\",\"level\":\"ERROR\",\"message\":\"Failed to sync pod\",\"service\":\"alpha\"}"));

        String out = stats.render(Ansi.resolve(false));

        // Extract source lines - format: "  <name>                           <count>"
        Pattern p = Pattern.compile("^\\s{2}(\\S+)\\s+(\\d+)\\s*$", Pattern.MULTILINE);
        Matcher m = p.matcher(out);
        var sources = new java.util.ArrayList<String>();
        while (m.find()) {
            sources.add(m.group(1));
        }

        assertEquals(2, sources.size(), "output:\n" + out);
        // First-seen order: zeta came first (in the first log line added)
        assertEquals("zeta", sources.get(0));
        assertEquals("alpha", sources.get(1));
    }

    @Test
    @DisplayName("order does not depend on insertion order of unrelated keys")
    void orderIndependentOfUnrelatedKeyInsertion() {
        // Create two collectors with same data but different insertion order of
        // unrelated keys (e.g., adding INFO lines before/after)
        StatsCollector stats1 = new StatsCollector();
        stats1.add(parser.parse("2026-08-15 09:00:57,000 ERROR payment declined"));
        stats1.add(parser.parse("2026-08-15 09:00:49,000 INFO unrelated info line"));
        stats1.add(parser.parse("2026-08-15 09:00:59,000 ERROR Failed to sync pod"));

        StatsCollector stats2 = new StatsCollector();
        stats2.add(parser.parse("2026-08-15 09:00:49,000 INFO unrelated info line"));
        stats2.add(parser.parse("2026-08-15 09:00:57,000 ERROR payment declined"));
        stats2.add(parser.parse("2026-08-15 09:00:59,000 ERROR Failed to sync pod"));

        String out1 = stats1.render(Ansi.resolve(false));
        String out2 = stats2.render(Ansi.resolve(false));

        // Problem order should be identical
        Pattern p = Pattern.compile("^\\s+(\\d+)×\\s+(ERROR|WARN)\\s+(.+)$", Pattern.MULTILINE);
        var probs1 = new java.util.ArrayList<String>();
        var probs2 = new java.util.ArrayList<String>();
        for (var m : new java.util.ArrayList<Matcher>()) {
        }
        Matcher m1 = p.matcher(out1);
        Matcher m2 = p.matcher(out2);
        while (m1.find()) probs1.add(stripWhen(m1.group(3)));
        while (m2.find()) probs2.add(stripWhen(m2.group(3)));

        assertEquals(probs1, probs2);
    }

    @Test
    @DisplayName("problems with different counts ordered by count desc regardless of severity")
    void problemsDifferentCountsOrderedByCountDesc() {
        StatsCollector stats = new StatsCollector();

        // 4× WARN (lower severity, higher count) should come before 1× ERROR (higher severity, lower count)
        for (int i = 0; i < 4; i++) {
            stats.add(parser.parse("2026-08-15 09:00:55,000 WARN  Watch died gracefully"));
        }
        stats.add(parser.parse("2026-08-15 09:00:57,000 ERROR Fatal crash"));

        String out = stats.render(Ansi.resolve(false));

        Pattern p = Pattern.compile("^\\s+(\\d+)×\\s+(ERROR|WARN)\\s+(.+)$", Pattern.MULTILINE);
        Matcher m = p.matcher(out);
        var problems = new java.util.ArrayList<String>();
        var counts = new java.util.ArrayList<Integer>();
        while (m.find()) {
            counts.add(Integer.parseInt(m.group(1)));
            problems.add(m.group(2) + " " + stripWhen(m.group(3)));
        }

        assertEquals(2, problems.size());
        // 4× WARN first (higher count), then 1× ERROR
        assertEquals(4, counts.get(0));
        assertEquals("WARN Watch died gracefully", problems.get(0));
        assertEquals(1, counts.get(1));
        assertEquals("ERROR Fatal crash", problems.get(1));

        // Also test 2×, 4×, 1× ordering
        StatsCollector stats2 = new StatsCollector();
        stats2.add(parser.parse("2026-08-15 09:00:57,000 ERROR one"));
        for (int i = 0; i < 2; i++) stats2.add(parser.parse("2026-08-15 09:00:58,000 ERROR two"));
        for (int i = 0; i < 4; i++) stats2.add(parser.parse("2026-08-15 09:00:59,000 WARN three"));

        String out2 = stats2.render(Ansi.resolve(false));
        Matcher m2 = p.matcher(out2);
        var problems2 = new java.util.ArrayList<String>();
        var counts2 = new java.util.ArrayList<Integer>();
        while (m2.find()) {
            counts2.add(Integer.parseInt(m2.group(1)));
            problems2.add(stripWhen(m2.group(3)));
        }

        assertEquals(3, problems2.size());
        assertEquals(List.of(4, 2, 1), counts2);
        assertEquals("three", problems2.get(0));   // 4× WARN
        assertEquals("two", problems2.get(1));     // 2× ERROR
        assertEquals("one", problems2.get(2));     // 1× ERROR
    }

    @Test
    @DisplayName("cap keeps highest-count problems when more than 8")
    void capKeepsHighestCountProblems() {
        StatsCollector stats = new StatsCollector();

        // Add 10 distinct problems with counts 1..10 using unique messages
        for (int i = 1; i <= 10; i++) {
            for (int j = 0; j < i; j++) {
                stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:00Z\",\"level\":\"ERROR\",\"message\":\"problem" + i + " unique" + i + "\"}"));
            }
        }

        String out = stats.render(Ansi.resolve(false));

        Pattern p = Pattern.compile("^\\s+(\\d+)×\\s+ERROR\\s+(.+)$", Pattern.MULTILINE);
        Matcher m = p.matcher(out);
        var counts = new java.util.ArrayList<Integer>();
        while (m.find()) {
            counts.add(Integer.parseInt(m.group(1)));
        }

        // Should only show top 8 (counts 10 down to 3)
        assertEquals(8, counts.size());
        assertEquals(List.of(10, 9, 8, 7, 6, 5, 4, 3), counts);
    }

    @Test
    @DisplayName("header uses singular 'line' when there is only one")
    void headerSingularForOneLine() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:00Z\",\"level\":\"INFO\",\"message\":\"only one\"}"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("1 line"), out);
        assertFalse(out.contains("1 lines"), out);
    }

    @Test
    @DisplayName("problem line shows first and last seen time when a problem repeats")
    void problemShowsFirstAndLastTime() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:01Z\",\"level\":\"warn\",\"message\":\"disk pressure on web-1\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:05:30Z\",\"level\":\"warn\",\"message\":\"disk pressure on web-1\"}"));

        String out = stats.render(Ansi.resolve(false));
        String line = problemLine(out, "disk pressure");
        assertTrue(line.contains("2×"), out);
        assertTrue(line.contains("09:00:01 → 09:05:30"), out);
    }

    @Test
    @DisplayName("problem line shows a single time when the problem was seen once")
    void problemShowsSingleTimeWhenSeenOnce() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:01Z\",\"level\":\"warn\",\"message\":\"disk pressure\"}"));

        String out = stats.render(Ansi.resolve(false));
        String line = problemLine(out, "disk pressure");
        assertTrue(line.contains("09:00:01"), out);
        assertFalse(line.contains("→"), out);
    }

    @Test
    @DisplayName("problem order is by count by default even when another problem started first")
    void problemOrderIsCountByDefault() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:01Z\",\"level\":\"warn\",\"message\":\"disk pressure\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:01:00Z\",\"level\":\"error\",\"message\":\"upstream refused\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:02:00Z\",\"level\":\"error\",\"message\":\"upstream refused\"}"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("upstream refused") && out.contains("disk pressure"), out);
        assertTrue(out.indexOf("upstream refused") < out.indexOf("disk pressure"), out);
    }

    @Test
    @DisplayName("--sort-first-seen orders problems by when they were first seen")
    void problemOrderFollowsFirstSeenWithFlag() {
        StatsCollector stats = new StatsCollector();
        stats.sortByFirstSeen = true;
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:00:01Z\",\"level\":\"warn\",\"message\":\"disk pressure\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:01:00Z\",\"level\":\"error\",\"message\":\"upstream refused\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T09:02:00Z\",\"level\":\"error\",\"message\":\"upstream refused\"}"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("disk pressure") && out.contains("upstream refused"), out);
        assertTrue(out.indexOf("disk pressure") < out.indexOf("upstream refused"), out);
    }

    @Test
    @DisplayName("--sort-first-seen orders problems across midnight, not just by clock time")
    void problemOrderFollowsFirstSeenAcrossMidnight() {
        StatsCollector stats = new StatsCollector();
        stats.sortByFirstSeen = true;
        // Insert the later event first: a clock-only key would rank 00:00:10 before 23:59:50.
        stats.add(parser.parse("{\"timestamp\":\"2026-08-16T00:00:10Z\",\"level\":\"error\",\"message\":\"payment declined\"}"));
        stats.add(parser.parse("{\"timestamp\":\"2026-08-15T23:59:50Z\",\"level\":\"warn\",\"message\":\"disk pressure\"}"));

        String out = stats.render(Ansi.resolve(false));
        assertTrue(out.contains("disk pressure") && out.contains("payment declined"), out);
        assertTrue(out.indexOf("disk pressure") < out.indexOf("payment declined"), out);
    }

    @Test
    @DisplayName("undated problem lines carry no time")
    void undatedProblemShowsNoTime() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("{\"level\":\"warn\",\"message\":\"disk pressure\"}"));

        String out = stats.render(Ansi.resolve(false));
        String line = problemLine(out, "disk pressure");
        assertFalse(line.contains("→"), out);
        assertFalse(line.matches(".*\\d{2}:\\d{2}:\\d{2}.*"), out);
    }

    @Test
    @DisplayName("undated occurrences count without replacing the grouped problem's dated endpoints")
    void undatedOccurrencesPreserveGroupedTimeRange() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("""
            {"level":"warn","message":"disk pressure on web-1"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:01Z","level":"warn","message":"disk pressure on web-2"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:01:00Z","level":"error","message":"upstream refused"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:05:30Z","level":"error","message":"disk pressure on web-3"}"""));
        stats.add(parser.parse("""
            {"level":"error","message":"disk pressure on web-4"}"""));

        assertEquals(List.of(
            "4× ERROR  disk pressure on web-3  09:00:01 → 09:05:30",
            "1× ERROR  upstream refused  09:01:00"
        ), problemRows(stats));
    }

    @Test
    @DisplayName("recurrences within the same displayed second show one time")
    void repeatedProblemWithinSameSecondShowsSingleTime() {
        StatsCollector stats = new StatsCollector();
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:01.100Z","level":"error","message":"upstream refused"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:01.900Z","level":"error","message":"upstream refused"}"""));

        assertEquals(List.of("2× ERROR  upstream refused  09:00:01"), problemRows(stats));
    }

    @Test
    @DisplayName("chronological order compares clock times across formats, then uses count and insertion order")
    void chronologicalOrderHandlesMixedFormatsAndTies() {
        StatsCollector stats = new StatsCollector();
        stats.sortByFirstSeen = true;
        stats.add(parser.parse("""
            {"level":"error","message":"missing timestamp"}"""));
        stats.add(parser.parse("2026-08-15 09:05:00,100 ERROR org.apache.hadoop.X: upstream refused"));
        stats.add(parser.parse("2026-08-15 09:00:01,100 WARN org.apache.hadoop.X: disk pressure"));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:01Z","level":"error","message":"cache unavailable"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:01Z","level":"warn","message":"queue stalled"}"""));
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:06:00Z","level":"warn","message":"queue stalled"}"""));
        for (int i = 0; i < 2; i++) {
            stats.add(parser.parse("""
                {"level":"error","message":"missing timestamp"}"""));
        }

        assertEquals(List.of(
            "2× WARN   queue stalled  09:00:01 → 09:06:00",
            "1× WARN   disk pressure  09:00:01",
            "1× ERROR  cache unavailable  09:00:01",
            "1× ERROR  upstream refused  09:05:00",
            "3× ERROR  missing timestamp"
        ), problemRows(stats));
    }

    @Test
    @DisplayName("chronological ranking selects the eight displayed problems before truncating")
    void chronologicalOrderAppliesBeforeProblemLimit() {
        StatsCollector stats = new StatsCollector();
        stats.sortByFirstSeen = true;
        List<String> newestFirst = List.of("upstream refused", "disk pressure", "cache unavailable",
            "queue stalled", "connection lost", "volume full", "worker stopped", "request rejected");
        for (int i = 0; i < newestFirst.size(); i++) {
            stats.add(parser.parse("""
                {"timestamp":"2026-08-15T09:00:0%dZ","level":"error","message":"%s"}"""
                .formatted(newestFirst.size() - i, newestFirst.get(i))));
        }
        stats.add(parser.parse("""
            {"timestamp":"2026-08-15T09:00:00Z","level":"error","message":"network unreachable"}"""));

        List<String> rows = problemRows(stats);
        assertEquals(8, rows.size(), rows.toString());
        assertEquals("1× ERROR  network unreachable  09:00:00", rows.getFirst());
        assertFalse(rows.stream().anyMatch(row -> row.contains("upstream refused")), rows.toString());
    }

    private static List<String> problemRows(StatsCollector stats) {
        return stats.render(Ansi.resolve(false)).lines()
            .map(String::strip)
            .filter(row -> row.matches("\\d+× .*"))
            .toList();
    }

    /** Drop the trailing first/last-seen time from a problem row, for order-only assertions. */
    private static String stripWhen(String row) {
        return row.replaceFirst("\\s+\\d{2}:\\d{2}:\\d{2}( → \\d{2}:\\d{2}:\\d{2})?$", "");
    }

    /** The rendered problems-section line containing the given message fragment. */
    private static String problemLine(String out, String fragment) {
        return out.lines()
            .filter(l -> l.contains(fragment))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no line containing '" + fragment + "':\n" + out));
    }
}
