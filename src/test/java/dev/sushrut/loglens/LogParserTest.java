package dev.sushrut.loglens;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for format detection.
 *
 * Two things are being defended here. First, that each supported format yields
 * the right level and message - the visible behaviour. Second, and more
 * important, that the ordered fall-through does not mis-claim lines: a permissive
 * matcher stealing a line from a specific one is how this parser breaks, and it
 * breaks silently.
 */
class LogParserTest {

    private final LogParser parser = new LogParser(null);

    @Nested
    @DisplayName("JSON")
    class Json {

        @Test
        @DisplayName("well-known fields are lifted out, others preserved")
        void liftsKnownFields() {
            LogEntry e = parser.parse(
                "{\"timestamp\":\"2026-08-15T09:00:03Z\",\"level\":\"ERROR\","
                + "\"requestId\":\"9f2c-a1\",\"message\":\"boom\",\"service\":\"api\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("boom", e.message);
            assertEquals("9f2c-a1", e.requestId);
            assertEquals("api", e.extras.get("service"));
        }

        @Test
        @DisplayName("alternate field spellings are understood")
        void alternateSpellings() {
            LogEntry e = parser.parse(
                "{\"ts\":\"2026-08-15T09:00:04Z\",\"severity\":\"SEVERE\","
                + "\"msg\":\"disk full\",\"trace_id\":\"abc\"}");
            assertEquals(Level.ERROR, e.level);
            assertEquals("disk full", e.message);
            assertEquals("abc", e.requestId);
        }

        @Test
        @DisplayName("malformed JSON falls through rather than throwing")
        void malformedJsonFallsThrough() {
            LogEntry e = parser.parse("{\"level\":\"ERROR\", broken");
            assertEquals(LogEntry.Kind.PLAIN, e.kind);
        }
    }

    @Nested
    @DisplayName("Airflow")
    class Airflow {

        @Test
        @DisplayName("scheduler format, no {file:line}")
        void schedulerFormat() {
            LogEntry e = parser.parse(
                "[2026-08-15T09:00:49.306661Z +0000] INFO - Kubernetes watch timed out");
            assertEquals(LogEntry.Kind.AIRFLOW, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("Kubernetes watch timed out", e.message);
        }

        @Test
        @DisplayName("task format carries {file:line} as a field")
        void taskFormat() {
            LogEntry e = parser.parse(
                "[2026-08-15T09:00:49.306661Z +0000] {taskinstance.py:1234} WARNING - retry 2");
            assertEquals(Level.WARN, e.level);
            assertEquals("retry 2", e.message);
            assertEquals("taskinstance.py:1234", e.extras.get("at"));
        }

        /**
         * Regression: the kubectl --prefix pattern ^\[([^\]]+)]\s+ matched
         * Airflow's leading timestamp bracket and treated the timestamp as a pod
         * name, so every Airflow line was mis-sourced.
         */
        @Test
        @DisplayName("the timestamp bracket is not mistaken for a pod prefix")
        void timestampIsNotAPodPrefix() {
            LogEntry e = parser.parse(
                "[2026-08-15T09:00:49.306661Z +0000] INFO - watch restarted");
            assertNull(e.source, "a timestamp must never be parsed as a source");
        }
    }

    @Nested
    @DisplayName("log4j family")
    class Log4j {

        @Test
        @DisplayName("Spark's two-digit date, with logger")
        void spark() {
            LogEntry e = parser.parse("26/08/15 09:00:49 INFO SparkContext: Running Spark 3.5.0");
            assertEquals(Level.INFO, e.level);
            assertEquals("Running Spark 3.5.0", e.message);
            assertEquals("SparkContext", e.extras.get("logger"));
        }

        @Test
        @DisplayName("Hadoop's comma millis and fully-qualified logger")
        void hadoop() {
            LogEntry e = parser.parse(
                "2026-08-15 09:00:51,306 ERROR org.apache.hadoop.hdfs.DataStreamer: broken pipe");
            assertEquals(Level.ERROR, e.level);
            assertEquals("broken pipe", e.message);
            assertEquals("org.apache.hadoop.hdfs.DataStreamer", e.extras.get("logger"));
        }

        @Test
        @DisplayName("log4j2 thread is captured separately from logger")
        void log4j2WithThread() {
            LogEntry e = parser.parse(
                "2026-08-15 09:00:53,102 INFO  [main] o.a.s.executor.Executor: running task");
            assertEquals("main", e.extras.get("thread"));
            assertEquals("o.a.s.executor.Executor", e.extras.get("logger"));
        }

        @Test
        @DisplayName("Kafka's bracketed timestamp")
        void kafkaBracketed() {
            LogEntry e = parser.parse("[2026-08-15 09:00:54,306] INFO started broker 1");
            assertEquals(Level.INFO, e.level);
            assertTrue(e.message.contains("started broker 1"));
        }

        @Test
        @DisplayName("Python logging's dash-separated shape")
        void pythonLogging() {
            LogEntry e = parser.parse(
                "2026-08-15 09:00:56,306 - airflow.models.dagbag - INFO - Filling up the DagBag");
            assertEquals(Level.INFO, e.level);
            assertEquals("Filling up the DagBag", e.message);
            assertEquals("airflow.models.dagbag", e.extras.get("logger"));
        }
    }

    @Nested
    @DisplayName("klog and logfmt")
    class KlogAndLogfmt {

        @Test
        @DisplayName("klog severity letter maps to a level")
        void klogSeverityLetter() {
            LogEntry e = parser.parse("E0815 09:00:07.001456    1 kubelet.go:1893] Failed to sync pod");
            assertEquals(LogEntry.Kind.KLOG, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("Failed to sync pod", e.message);
        }

        @Test
        @DisplayName("klog with leading timestamp (docker -t / kubectl --timestamps)")
        void klogWithLeadingTimestamp() {
            LogEntry e = parser.parse("2026-01-01T00:00:00Z I0101 00:00:00.000000 1 main.go:1] started");
            assertEquals(LogEntry.Kind.KLOG, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("started", e.message);
            assertEquals("2026-01-01T00:00:00Z", e.timestamp);
        }

        @Test
        @DisplayName("logfmt key/value pairs become fields")
        void logfmt() {
            LogEntry e = parser.parse(
                "level=warn ts=2026-08-15T09:00:05Z msg=\"retry budget exhausted\" service=ingress");
            assertEquals(LogEntry.Kind.LOGFMT, e.kind);
            assertEquals(Level.WARN, e.level);
            assertEquals("retry budget exhausted", e.message);
            assertEquals("ingress", e.extras.get("service"));
        }

        /**
         * The logfmt guard: prose containing an equals sign must not be claimed as
         * structured. Without the "line must open with key=" and coverage checks,
         * ordinary sentences were misclassified.
         */
        @Test
        @DisplayName("prose containing '=' is not misread as logfmt")
        void proseIsNotLogfmt() {
            LogEntry e = parser.parse("the connection = refused by upstream host and we gave up");
            assertEquals(LogEntry.Kind.PLAIN, e.kind);
        }

        @Test
        @DisplayName("docker -t style: leading timestamp then logfmt payload")
        void leadingTimestampThenLogfmt() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:00Z level=info msg=\"container started\" pod=web-1");
            assertEquals(LogEntry.Kind.LOGFMT, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("container started", e.message);
            assertEquals("2026-08-15T09:00:00Z", e.timestamp);
            assertEquals("web-1", e.extras.get("pod"));
        }

        @Test
        @DisplayName("leading timestamp then JSON payload with spaces (docker -t): parses as JSON")
        void leadingTimestampThenJson() {
            // docker -t emits "timestamp payload" with no host/ident. The syslog
            // regex used to split at the first space inside the JSON and misparse
            // it; the guard now rejects those lines so they reach the JSON parser.
            LogEntry e = parser.parse(
                "2026-08-15T09:00:01Z {\"level\":\"warn\",\"message\":\"disk pressure\",\"node\":\"web-1\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.WARN, e.level);
            assertEquals("disk pressure", e.message);
            assertEquals("2026-08-15T09:00:01Z", e.timestamp);
            assertEquals("web-1", e.extras.get("node"));
        }

        @Test
        @DisplayName("leading timestamp then single-word JSON message (docker -t): parses as JSON")
        void leadingTimestampThenSingleWordJson() {
            // No space inside the JSON, so the syslog regex never splits it;
            // the line still has to reach the JSON parser with its timestamp.
            LogEntry e = parser.parse(
                "2026-08-15T09:00:01Z {\"level\":\"warn\",\"message\":\"pressure\",\"node\":\"web-1\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.WARN, e.level);
            assertEquals("pressure", e.message);
            assertEquals("2026-08-15T09:00:01Z", e.timestamp);
            assertEquals("web-1", e.extras.get("node"));
        }

        @Test
        @DisplayName("docker -t journald JSON keeps its source through the generic fallback")
        void genericFallbackKeepsJsonSource() {
            // The brace guard routes this to tryGeneric; the JSON parser lifts
            // SYSLOG_IDENTIFIER into the source and maps PRIORITY 3 to ERROR.
            // The source must survive the generic entry construction, or
            // --where and the by-source stats miss the line.
            LogEntry e = parser.parse(
                "2026-08-15T09:00:01Z {\"MESSAGE\":\"disk pressure\",\"PRIORITY\":\"3\",\"SYSLOG_IDENTIFIER\":\"sshd\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("disk pressure", e.message);
            assertEquals("sshd", e.source);
            assertEquals("2026-08-15T09:00:01Z", e.timestamp);
        }

        @Test
        @DisplayName("klog-style line: leading timestamp, then klog where ident could be mistaken for timestamp fragment")
        void leadingTimestampThenKlog() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:00Z E0815 00:00:00.123456 1 db.go:99] connection refused");
            assertEquals(LogEntry.Kind.KLOG, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("connection refused", e.message);
            assertEquals("2026-08-15T09:00:00Z", e.timestamp);
        }

        @Test
        @DisplayName("JSON payload with its own timestamp: leading timestamp wins")
        void jsonPayloadOwnTimestampLosesToLeading() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:00Z {\"timestamp\":\"2026-08-15T10:30:00Z\",\"level\":\"info\",\"message\":\"payload clock differs\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("payload clock differs", e.message);
            assertEquals("2026-08-15T09:00:00Z", e.timestamp, "leading timestamp wins over payload timestamp");
        }
    }

    @Nested
    @DisplayName("prefixes")
    class Prefixes {

        @Test
        @DisplayName("kubectl --prefix yields the pod as source")
        void kubectlPrefix() {
            LogEntry e = parser.parse(
                "[pod/backend-7d9f-x4k2/app] {\"level\":\"INFO\",\"message\":\"hi\"}");
            assertEquals("backend-7d9f-x4k2", e.source);
            assertEquals("hi", e.message);
        }

        @Test
        @DisplayName("docker compose prefix yields the service as source")
        void composePrefix() {
            LogEntry e = parser.parse(
                "backend-1  | {\"level\":\"INFO\",\"message\":\"hi\"}");
            assertEquals("backend-1", e.source);
            assertEquals("hi", e.message);
        }

        @Test
        @DisplayName("prose containing a pipe is not treated as prefixed")
        void pipeInProseIsNotAPrefix() {
            LogEntry e = parser.parse("choose a | b to continue");
            assertEquals(LogEntry.Kind.PLAIN, e.kind);
            assertNull(e.source);
        }
    }

    @Nested
    @DisplayName("continuations")
    class Continuations {

        @Test
        @DisplayName("an indented stack frame is a continuation")
        void indentedFrame() {
            LogEntry e = parser.parse("\tat com.foo.Client.connect(Client.java:42)");
            assertEquals(LogEntry.Kind.CONTINUATION, e.kind);
        }

        @Test
        @DisplayName("Caused by is a continuation")
        void causedBy() {
            assertEquals(LogEntry.Kind.CONTINUATION,
                parser.parse("Caused by: java.net.SocketException").kind);
        }

        @Test
        @DisplayName("... N more is a continuation")
        void nMore() {
            assertEquals(LogEntry.Kind.CONTINUATION, parser.parse("\t... 24 more").kind);
        }

        @Test
        @DisplayName("an indented JSON object is a real entry, not a continuation")
        void indentedJsonIsAnEntry() {
            LogEntry e = parser.parse("  {\"level\":\"INFO\",\"message\":\"indented\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
        }

        @Test
        @DisplayName("a compose-wrapped frame is still a continuation")
        void prefixedFrame() {
            LogEntry e = parser.parse("backend-1  | \tat com.foo.Client.connect(Client.java:42)");
            assertEquals(LogEntry.Kind.CONTINUATION, e.kind);
        }
    }

    @Nested
    @DisplayName("fall-through")
    class FallThrough {

        @Test
        @DisplayName("a line with neither timestamp nor level stays verbatim")
        void plainStaysPlain() {
            String raw = "Running /usr/local/airflow_interceptor/start_airflow scheduler";
            LogEntry e = parser.parse(raw);
            assertEquals(LogEntry.Kind.PLAIN, e.kind);
            assertEquals(raw, e.raw);
        }

        @Test
        @DisplayName("an empty line does not throw")
        void emptyLine() {
            assertNotNull(parser.parse(""));
        }

        @Test
        @DisplayName("--trace-field overrides correlation detection")
        void traceFieldOverride() {
            LogParser custom = new LogParser("myCorrelation");
            LogEntry e = custom.parse(
                "{\"level\":\"INFO\",\"message\":\"x\",\"myCorrelation\":\"zz\",\"requestId\":\"ignored\"}");
            assertEquals("zz", e.requestId);
            // The default field must remain an ordinary field when overridden.
            assertEquals("ignored", e.extras.get("requestId"));
        }

        @Test
        @DisplayName("regression: plain line with leading timestamp and level token still gets generic treatment")
        void genericStillHandlesPlainLineWithTimestamp() {
            // This line has a leading timestamp, a level token (ERROR), and a
            // logfmt-style field (code=5). Before the fix, the generic matcher
            // handled it. After the fix, it should still work the same way.
            LogEntry e = parser.parse("2026-01-01T00:00:00Z ERROR something failed code=5");
            assertEquals(LogEntry.Kind.LOG4J, e.kind, "generic fallback uses LOG4J kind");
            assertEquals(Level.ERROR, e.level);
            assertEquals("something failed code=5", e.message);
            assertEquals("2026-01-01T00:00:00Z", e.timestamp);
        }

        @Test
        @DisplayName("regression: timestamp, level token, and trailing key=value pairs keep the ERROR level")
        void genericKeepsLevelWithTrailingPairs() {
            // Reviewer-requested check: this exact line was parsed on main
            // (f61959f) and on this branch — identical results (LOG4J kind,
            // ERROR level), so the structured-payload changes did not regress
            // the generic fallback. The remainder "ERROR failed code=5 retry=2"
            // is not a structured format on its own (it does not open with
            // key=), so tryGeneric falls through to level extraction as before.
            LogEntry e = parser.parse("2026-01-01T00:00:00Z ERROR failed code=5 retry=2");
            assertEquals(LogEntry.Kind.LOG4J, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("failed code=5 retry=2", e.message);
            assertEquals("2026-01-01T00:00:00Z", e.timestamp);
        }
    }

    @Nested
    @DisplayName("syslog / journald")
    class Syslog {

        @Test
        @DisplayName("journalctl short-iso around a logfmt payload: payload level and fields win")
        void shortIsoLogfmtPayload() {
            LogEntry e = parser.parse("2026-11-24T10:22:01+0530 omnissiah dockerd[812]: "
                + "time=\"2026-11-24T10:22:01.123+05:30\" level=error msg=\"resolver failed\" dns-server=1.1.1.1:53");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("resolver failed", e.message);
            assertEquals("dockerd", e.source);
            assertEquals("2026-11-24T10:22:01+0530", e.timestamp);
            assertEquals("1.1.1.1:53", e.extras.get("dns-server"));
            assertEquals("812", e.extras.get("pid"));
        }

        @Test
        @DisplayName("short-precise (microseconds) and classic syslog timestamps are accepted")
        void otherTimestampDialects() {
            assertEquals(LogEntry.Kind.SYSLOG,
                parser.parse("2026-11-24T10:22:01.123456+0530 h sshd[9]: Accepted publickey").kind);
            LogEntry classic = parser.parse("Nov  4 10:22:12 omnissiah systemd[1]: Started Daily apt.");
            assertEquals(LogEntry.Kind.SYSLOG, classic.kind);
            assertEquals("Nov  4 10:22:12", classic.timestamp);
            assertEquals("systemd", classic.source);
        }

        @Test
        @DisplayName("a payload with no stated level stays UNKNOWN rather than guessed")
        void noLevelStaysUnknown() {
            LogEntry e = parser.parse(
                "2026-11-24T10:22:09+0530 h systemd-resolved[640]: Failed to send hostname reply: Connection timed out");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals(Level.UNKNOWN, e.level);
        }

        @Test
        @DisplayName("an explicit level marker in an unstructured payload is honoured")
        void explicitMarker() {
            assertEquals(Level.WARN, parser.parse(
                "2026-11-24T10:22:11+0530 h NetworkManager[901]: <warn>  dhcp4 (eth0): request timed out").level);
            assertEquals(Level.ERROR, parser.parse(
                "2026-11-24T10:22:05+0530 h tailscaled[1]: 2026/11/24 10:22:05 magicsock: error: no DERP").level);
        }

        @Test
        @DisplayName("cloudflared short level tokens (ERR, INF, WRN, DBG, TRC, CRIT) are parsed and stripped")
        void cloudflaredShortLevels() {
            // ERR -> ERROR
            LogEntry e1 = parser.parse("2026-11-24T10:22:01+0530 h cloudflared[1]: 2026-11-24T04:52:01Z ERR connection failed");
            assertEquals(Level.ERROR, e1.level);
            assertEquals("connection failed", e1.message);

            // INF -> INFO
            LogEntry e2 = parser.parse("2026-11-24T10:22:02+0530 h cloudflared[1]: 2026-11-24T04:52:02Z INF connected");
            assertEquals(Level.INFO, e2.level);
            assertEquals("connected", e2.message);

            // WRN -> WARN
            LogEntry e3 = parser.parse("2026-11-24T10:22:03+0530 h cloudflared[1]: 2026-11-24T04:52:03Z WRN retrying");
            assertEquals(Level.WARN, e3.level);
            assertEquals("retrying", e3.message);

            // DBG -> DEBUG
            LogEntry e4 = parser.parse("2026-11-24T10:22:04+0530 h cloudflared[1]: 2026-11-24T04:52:04Z DBG debug info");
            assertEquals(Level.DEBUG, e4.level);
            assertEquals("debug info", e4.message);

            // TRC -> TRACE
            LogEntry e5 = parser.parse("2026-11-24T10:22:05+0530 h cloudflared[1]: 2026-11-24T04:52:05Z TRC trace info");
            assertEquals(Level.TRACE, e5.level);
            assertEquals("trace info", e5.message);

            // CRIT -> FATAL
            LogEntry e6 = parser.parse("2026-11-24T10:22:06+0530 h cloudflared[1]: 2026-11-24T04:52:06Z CRIT critical failure");
            assertEquals(Level.FATAL, e6.level);
            assertEquals("critical failure", e6.message);
        }

        @Test
        @DisplayName("a bare word in prose is not a severity")
        void proseIsNotSeverity() {
            assertEquals(Level.UNKNOWN, parser.parse(
                "2026-11-24T10:22:12+0530 h systemd[1]: Stopped Error Reporting Service.").level);
        }

        @Test
        @DisplayName("log4j lines with a T timestamp are not stolen by the syslog parser")
        void log4jNotStolen() {
            LogEntry e = parser.parse("2026-08-15T09:00:49,306 INFO SparkContext: Running Spark");
            assertEquals(LogEntry.Kind.LOG4J, e.kind);
            assertEquals(Level.INFO, e.level);
        }

        @Test
        @DisplayName("journalctl banner lines print verbatim")
        void bannerIsPlain() {
            assertEquals(LogEntry.Kind.PLAIN, parser.parse("-- Boot 1a2b3c4d5e6f --").kind);
        }

        @Test
        @DisplayName("syslog around a logfmt payload keeps SYSLOG kind and lifts payload fields")
        void syslogWithLogfmtPayload() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:00Z web-1 dockerd[812]: level=info msg=\"container started\" id=abc123");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("container started", e.message);
            assertEquals("dockerd", e.source);
            assertEquals("2026-08-15T09:00:00Z", e.timestamp);
            assertEquals("abc123", e.extras.get("id"));
            assertEquals("812", e.extras.get("pid"));
        }

        @Test
        @DisplayName("syslog around a JSON payload keeps SYSLOG kind and lifts payload fields")
        void syslogWithJsonPayload() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:01Z web-1 myproc[123]: {\"level\":\"error\",\"message\":\"boom\",\"requestId\":\"req-1\"}");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("boom", e.message);
            assertEquals("myproc", e.source);
            assertEquals("2026-08-15T09:00:01Z", e.timestamp);
            assertEquals("req-1", e.requestId);
            assertEquals("123", e.extras.get("pid"));
        }

        @Test
        @DisplayName("journald line with spaced JSON payload stays SYSLOG; the JSON guard does not over-reject")
        void journaldJsonPayloadWithSpacesStaysSyslog() {
            // The text after the timestamp is "host1 appd[101]: {...}", which
            // is not JSON, so the docker -t guard must leave this genuine
            // syslog/journald line alone even though the payload contains
            // spaces.
            LogEntry e = parser.parse(
                "2026-08-15T09:00:01+0000 host1 appd[101]: {\"level\":\"warn\",\"message\":\"disk pressure\"}");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals("appd", e.source);
            assertEquals(Level.WARN, e.level);
            assertEquals("disk pressure", e.message);
            assertEquals("2026-08-15T09:00:01+0000", e.timestamp);
            assertEquals("101", e.extras.get("pid"));
        }

        @Test
        @DisplayName("syslog with a placeholder brace host stays SYSLOG; only JSON payloads are rejected")
        void syslogPlaceholderBraceHostStaysSyslog() {
            // The host "{unknown}" starts with a brace, but the text after the
            // timestamp is not JSON, so this genuine classic-syslog line must
            // keep its kind, source, pid and level instead of degrading to
            // plain text (the generic matcher cannot take a month-name
            // timestamp).
            LogEntry e = parser.parse("Nov 24 10:22:01 {unknown} sshd[123]: <warn> test");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals("sshd", e.source);
            assertEquals(Level.WARN, e.level);
            assertEquals("<warn> test", e.message);
            assertEquals("Nov 24 10:22:01", e.timestamp);
            assertEquals("123", e.extras.get("pid"));
        }

        @Test
        @DisplayName("syslog with an empty brace host stays SYSLOG; '{}' plus trailing text is not a JSON payload")
        void syslogEmptyBraceHostStaysSyslog() {
            // The host "{}" starts with a brace, but "{} sshd[123]: <warn> test"
            // is not a single JSON object — trailing tokens must make the guard
            // reject it — so this genuine syslog line keeps its kind, source
            // and level instead of degrading to plain text.
            LogEntry e = parser.parse("Nov 24 10:22:01 {} sshd[123]: <warn> test");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals("sshd", e.source);
            assertEquals(Level.WARN, e.level);
            assertEquals("<warn> test", e.message);
            assertEquals("Nov 24 10:22:01", e.timestamp);
            assertEquals("123", e.extras.get("pid"));
        }

        @Test
        @DisplayName("syslog around plain text keeps SYSLOG kind and stays UNKNOWN without a level marker")
        void syslogWithPlainPayload() {
            LogEntry e = parser.parse(
                "2026-08-15T09:00:02Z web-1 sshd[456]: connection closed from 192.0.2.10");
            assertEquals(LogEntry.Kind.SYSLOG, e.kind);
            assertEquals(Level.UNKNOWN, e.level);
            assertEquals("connection closed from 192.0.2.10", e.message);
            assertEquals("sshd", e.source);
            assertEquals("2026-08-15T09:00:02Z", e.timestamp);
        }
    }

    @Nested
    @DisplayName("journalctl -o json")
    class JournaldJson {

        @Test
        @DisplayName("maps syslog priority to level and extracts fields")
        void mapsPriorityAndFields() {
            // PRIORITY=3 (err), MESSAGE, SYSLOG_IDENTIFIER, __REALTIME_TIMESTAMP (micros since epoch)
            String json = "{\"MESSAGE\":\"Failed to connect\",\"PRIORITY\":\"3\",\"SYSLOG_IDENTIFIER\":\"sshd\","
                + "\"__REALTIME_TIMESTAMP\":\"1732447321123456\",\"_HOSTNAME\":\"host\",\"_PID\":\"1234\"}";
            LogEntry e = parser.parse(json);
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.ERROR, e.level);
            assertEquals("Failed to connect", e.message);
            assertEquals("sshd", e.source);
            assertNotNull(e.timestamp); // converted from micros
            // _PID is kept (explicitly allowed), _UID is dropped (starts with _)
            assertEquals("1234", e.extras.get("_PID"));
            assertNull(e.extras.get("_UID"));
            // Journal fields removed from extras
            assertNull(e.extras.get("MESSAGE"));
            assertNull(e.extras.get("PRIORITY"));
            assertNull(e.extras.get("SYSLOG_IDENTIFIER"));
        }

        @Test
        @DisplayName("journal JSON timestamp uses system default zone, not hardcoded UTC")
        void journalTimestampUsesSystemZone() {
            // __REALTIME_TIMESTAMP = 1732447321123456 microseconds since epoch
            // = 2024-11-24T11:22:01.123Z in UTC
            // The parser must use ZoneId.systemDefault() so the rendered time-of-day
            // matches the machine's clock. This test computes the expected value in
            // the current JVM zone and asserts exact equality.
            String json = "{\"MESSAGE\":\"test\",\"PRIORITY\":\"6\","
                + "\"__REALTIME_TIMESTAMP\":\"1732447321123456\"}";
            LogEntry e = parser.parse(json);

            // Compute expected timestamp in the JVM's default zone
            long micros = 1732447321123456L;
            Instant instant = Instant.ofEpochMilli(micros / 1000);
            String expected = instant.atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

            assertEquals(expected, e.timestamp,
                "Timestamp must use system default zone. If this fails under TZ=Pacific/Apia, "
                + "the parser is hardcoding UTC or not using system zone.");
        }

        @Test
        @DisplayName("all syslog priority levels map correctly")
        void allPriorityLevels() {
            assertEquals(Level.FATAL, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"0\"}").level); // emerg
            assertEquals(Level.FATAL, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"1\"}").level); // alert
            assertEquals(Level.FATAL, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"2\"}").level); // crit
            assertEquals(Level.ERROR, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"3\"}").level); // err
            assertEquals(Level.WARN, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"4\"}").level);  // warning
            assertEquals(Level.INFO, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"5\"}").level);  // notice
            assertEquals(Level.INFO, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"6\"}").level);  // info
            assertEquals(Level.DEBUG, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"7\"}").level); // debug
        }

        @Test
        @DisplayName("unknown priority falls back to Level.from")
        void unknownPriorityFallback() {
            assertEquals(Level.UNKNOWN, parser.parse("{\"MESSAGE\":\"x\",\"PRIORITY\":\"99\"}").level);
        }

        @Test
        @DisplayName("non-journal JSON without MESSAGE/PRIORITY falls through to generic JSON")
        void nonJournalJsonFallsThrough() {
            LogEntry e = parser.parse("{\"level\":\"INFO\",\"message\":\"hello\",\"service\":\"api\"}");
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals(Level.INFO, e.level);
            assertEquals("hello", e.message);
            assertEquals("api", e.extras.get("service"));
        }

        @Test
        @DisplayName("requestId detection works in journal JSON")
        void requestIdDetection() {
            String json = "{\"MESSAGE\":\"request done\",\"PRIORITY\":\"6\",\"requestId\":\"abc-123\"}";
            LogEntry e = parser.parse(json);
            assertEquals("abc-123", e.requestId);
            assertNull(e.extras.get("requestId"));
        }

        @Test
        @DisplayName("drops journald internal fields, keeps _PID and _SYSTEMD_UNIT")
        void dropsInternalFields() {
            String json = "{\"MESSAGE\":\"test\",\"PRIORITY\":\"6\",\"SYSLOG_IDENTIFIER\":\"sshd\","
                + "\"__REALTIME_TIMESTAMP\":\"1732447321123456\",\"_PID\":\"1234\",\"_SYSTEMD_UNIT\":\"ssh.service\","
                + "\"__CURSOR\":\"abc\",\"_BOOT_ID\":\"xyz\",\"_MACHINE_ID\":\"mid\",\"_HOSTNAME\":\"host\","
                + "\"_TRANSPORT\":\"journal\",\"_UID\":\"0\",\"_GID\":\"0\",\"_COMM\":\"sshd\","
                + "\"_EXE\":\"/usr/bin/sshd\",\"_CMDLINE\":\"sshd -D\",\"SYSLOG_FACILITY\":\"4\","
                + "\"SYSLOG_TIMESTAMP\":\"Nov 24 10:22:01\",\"SYSLOG_RAW\":\"raw\",\"MESSAGE_ID\":\"abc123\","
                + "\"app_field\":\"keep-me\"}";
            LogEntry e = parser.parse(json);
            assertEquals(LogEntry.Kind.JSON, e.kind);
            assertEquals("test", e.message);
            assertEquals("sshd", e.source);
            // Kept fields
            assertEquals("1234", e.extras.get("_PID"));
            assertEquals("ssh.service", e.extras.get("_SYSTEMD_UNIT"));
            assertEquals("keep-me", e.extras.get("app_field"));
            // Dropped fields
            assertNull(e.extras.get("__CURSOR"));
            assertNull(e.extras.get("_BOOT_ID"));
            assertNull(e.extras.get("_MACHINE_ID"));
            assertNull(e.extras.get("_HOSTNAME"));
            assertNull(e.extras.get("_TRANSPORT"));
            assertNull(e.extras.get("_UID"));
            assertNull(e.extras.get("_GID"));
            assertNull(e.extras.get("_COMM"));
            assertNull(e.extras.get("_EXE"));
            assertNull(e.extras.get("_CMDLINE"));
            assertNull(e.extras.get("SYSLOG_FACILITY"));
            assertNull(e.extras.get("SYSLOG_TIMESTAMP"));
            assertNull(e.extras.get("SYSLOG_RAW"));
            assertNull(e.extras.get("MESSAGE_ID"));
        }

        @Test
        @DisplayName("MESSAGE as byte array decodes to UTF-8 string")
        void messageAsByteArray() {
            // [104, 105] = "hi"
            LogEntry e = parser.parse("{\"MESSAGE\":[104,105],\"PRIORITY\":\"6\"}");
            assertEquals("hi", e.message);
            assertEquals(Level.INFO, e.level);
        }

        @Test
        @DisplayName("MESSAGE as empty byte array gives placeholder")
        void messageAsEmptyByteArray() {
            LogEntry e = parser.parse("{\"MESSAGE\":[],\"PRIORITY\":\"6\"}");
            assertEquals("[binary 0 bytes]", e.message);
        }

        @Test
        @DisplayName("MESSAGE as byte array with invalid bytes still decodes valid ones")
        void messageAsByteArrayWithInvalid() {
            // [104, 256, 105] = "hi" (256 is invalid, skipped)
            LogEntry e = parser.parse("{\"MESSAGE\":[104,256,105],\"PRIORITY\":\"6\"}");
            assertEquals("hi", e.message);
        }

        @Test
        @DisplayName("MESSAGE as UTF-8 multi-byte sequence decodes correctly")
        void messageAsUtf8MultiByte() {
            // café = [99, 97, 102, 195, 169] (UTF-8: c a f é)
            LogEntry e = parser.parse("{\"MESSAGE\":[99,97,102,195,169],\"PRIORITY\":\"6\"}");
            assertEquals("café", e.message);
        }

        @Test
        @DisplayName("MESSAGE null or absent does not crash")
        void messageNullOrAbsent() {
            // MESSAGE null - treated as journal JSON with null message
            LogEntry e1 = parser.parse("{\"MESSAGE\":null,\"PRIORITY\":\"6\"}");
            assertNull(e1.message);
            assertEquals(Level.INFO, e1.level);
            assertEquals(LogEntry.Kind.JSON, e1.kind);

            // MESSAGE absent entirely - not treated as journal JSON (falls through to generic JSON)
            // Generic JSON path accepts any JSON object, so it's Kind.JSON with UNKNOWN level
            LogEntry e2 = parser.parse("{\"PRIORITY\":\"6\",\"other\":\"field\"}");
            assertEquals(LogEntry.Kind.JSON, e2.kind);
            assertEquals(Level.UNKNOWN, e2.level);
        }
    }
}
