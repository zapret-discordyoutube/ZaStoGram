package org.telegram.zastogram.pathtest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the ONE log of a path test: header, environment, hosts, one line per attempt, a summary table and a
 * plain-language verdict per host and profile, as text and as a JSONL twin.
 *
 * Attempt lines carry only the masked host id. The real host names appear in exactly one place, the hosts table, and
 * only when the person ticked "include real host names" for this run. No input of this class is a secret: hosts are
 * identified by {@link PathTestIds#hostId}, free text is limited to closed-vocabulary tokens, and the environment is
 * a map the runner fills with non-secret facts.
 *
 * Pure Java (no Android classes) so the layout and the verdict wiring are unit-tested on the JVM.
 */
public final class PathTestReport {

    public static final int FORMAT_VERSION = 1;

    public static final class Host {
        public final String id;
        public final String realName;
        public final int port;
        public final String kind;
        public final String role;
        public final String label;

        public Host(String realName, int port, String kind, String role, String label) {
            this.id = PathTestIds.hostId(realName, port);
            this.realName = realName;
            this.port = port;
            this.kind = PathTestIds.safeToken(kind);
            this.role = PathTestIds.safeToken(role);
            this.label = PathTestIds.safeToken(label);
        }
    }

    private final boolean includeRealNames;
    private final String fileName;
    private final String startedAtText;
    private final Map<String, String> environment;
    private final List<Host> hosts;
    private final List<PathTestAttempt> attempts = new ArrayList<>();
    private String finishedNote = "";

    public PathTestReport(String fileName, String startedAtText, boolean includeRealNames,
                          Map<String, String> environment, List<Host> hosts) {
        this.fileName = fileName;
        this.startedAtText = startedAtText;
        this.includeRealNames = includeRealNames;
        this.environment = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            this.environment.put(PathTestIds.safeToken(entry.getKey().toLowerCase(Locale.ROOT)),
                    cleanEnvironmentValue(entry.getValue()));
        }
        this.hosts = new ArrayList<>(hosts);
    }

    /** Facts like a device model or an operator name are free text: keep a plain character set and a short length. */
    static String cleanEnvironmentValue(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replaceAll("[^A-Za-z0-9 _.:/+()=,-]", "?");
        return cleaned.length() > 96 ? cleaned.substring(0, 96) : cleaned;
    }

    public synchronized void add(PathTestAttempt attempt) {
        attempts.add(attempt);
    }

    public synchronized void setFinishedNote(String note) {
        finishedNote = PathTestIds.safeToken(note);
    }

    public synchronized List<PathTestAttempt> attempts() {
        return new ArrayList<>(attempts);
    }

    // ------------------------------------------------------------------------------------------------ summary

    /** One row of the summary table: a host, a profile and a step. */
    public static final class Row {
        public String hostId;
        public String kind;
        public String role;
        public String profile;
        public String step;
        public int total;
        public int answered;
        public int alerts;
        public int rst;
        public int fin;
        public int silent;
        public int connectFailed;
        public int other;
        public List<Long> ttfbOfAnswered = new ArrayList<>();
        public String verdict = "";

        public String ttfbText() {
            if (ttfbOfAnswered.isEmpty()) {
                return "-";
            }
            List<Long> sorted = new ArrayList<>(ttfbOfAnswered);
            Collections.sort(sorted);
            return sorted.get(0) + "/" + sorted.get(sorted.size() / 2) + "/" + sorted.get(sorted.size() - 1);
        }
    }

    synchronized List<Row> summarize() {
        Map<String, Row> rows = new LinkedHashMap<>();
        for (PathTestAttempt a : attempts) {
            if (!PathTestAttempt.STEP_REAL_CLIENT.equals(a.step) && !PathTestAttempt.STEP_PLATFORM_TLS.equals(a.step)) {
                continue;
            }
            String key = a.hostId + "|" + a.profile + "|" + a.step;
            Row row = rows.get(key);
            if (row == null) {
                row = new Row();
                row.hostId = a.hostId;
                row.kind = a.kind;
                row.role = a.role;
                row.profile = a.profile;
                row.step = a.step;
                rows.put(key, row);
            }
            row.total++;
            switch (a.result) {
                case PathTestAttempt.SERVER_HELLO:
                case PathTestAttempt.OK:
                    row.answered++;
                    if (a.ms >= 0) {
                        row.ttfbOfAnswered.add(a.ms);
                    }
                    break;
                case PathTestAttempt.ALERT:
                    row.alerts++;
                    break;
                case PathTestAttempt.RST:
                    row.rst++;
                    break;
                case PathTestAttempt.FIN:
                    row.fin++;
                    break;
                case PathTestAttempt.SILENT:
                    row.silent++;
                    break;
                case PathTestAttempt.CONNECT_FAILED:
                case PathTestAttempt.FAILED:
                    row.connectFailed++;
                    break;
                default:
                    row.other++;
                    break;
            }
        }
        boolean controlsAllFail = controlsAllFail();
        for (Row row : rows.values()) {
            if (PathTestAttempt.STEP_REAL_CLIENT.equals(row.step)) {
                row.verdict = PathTestVerdict.judge(dnsFailed(row.hostId), realClientAttempts(row.hostId, row.profile),
                        controlsAllFail && !PathTestAttempt.ROLE_CONTROL.equals(row.role));
            }
        }
        // Worker threads finish in any order: keep the table in the order of the hosts table, real client before
        // the platform check (a real run on 2026-11-29 printed the rows of two hosts interleaved).
        List<Row> ordered = new ArrayList<>(rows.values());
        final List<String> hostOrder = new ArrayList<>();
        for (Host host : hosts) {
            hostOrder.add(host.id);
        }
        Collections.sort(ordered, (x, y) -> {
            int byHost = Integer.compare(hostOrder.indexOf(x.hostId), hostOrder.indexOf(y.hostId));
            if (byHost != 0) {
                return byHost;
            }
            return Integer.compare(PathTestAttempt.STEP_REAL_CLIENT.equals(x.step) ? 0 : 1,
                    PathTestAttempt.STEP_REAL_CLIENT.equals(y.step) ? 0 : 1);
        });
        return ordered;
    }

    private boolean controlsAllFail() {
        int controlAttempts = 0;
        for (PathTestAttempt a : attempts) {
            if (PathTestAttempt.ROLE_CONTROL.equals(a.role) && PathTestAttempt.STEP_REAL_CLIENT.equals(a.step)) {
                controlAttempts++;
                if (a.isAnswered()) {
                    return false;
                }
            }
        }
        return controlAttempts > 0;
    }

    private boolean dnsFailed(String hostId) {
        boolean seen = false;
        for (PathTestAttempt a : attempts) {
            if (a.hostId.equals(hostId) && PathTestAttempt.STEP_DNS.equals(a.step)) {
                seen = true;
                if (a.isAnswered()) {
                    return false;
                }
            }
        }
        return seen;
    }

    private List<PathTestAttempt> realClientAttempts(String hostId, String profile) {
        List<PathTestAttempt> out = new ArrayList<>();
        for (PathTestAttempt a : attempts) {
            if (a.hostId.equals(hostId) && a.profile.equals(profile)
                    && PathTestAttempt.STEP_REAL_CLIENT.equals(a.step)) {
                out.add(a);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------------- text

    public synchronized String toText() {
        StringBuilder out = new StringBuilder(8192);
        out.append("ZaStoGram path test, format ").append(FORMAT_VERSION).append('\n');
        out.append("file: ").append(fileName).append('\n');
        out.append("started: ").append(startedAtText).append('\n');
        out.append("real_host_names: ").append(includeRealNames ? "yes (ticked for this run)" : "no (masked ids only)")
                .append('\n');
        out.append("secrets: never recorded (no proxy secret, key, password, token or account data)\n");
        if (!finishedNote.isEmpty()) {
            out.append("finished: ").append(finishedNote).append('\n');
        }
        out.append("\n== environment ==\n");
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        out.append("\n== hosts ==\n");
        for (Host host : hosts) {
            out.append(host.id).append("  role=").append(host.role).append(" kind=").append(host.kind)
                    .append(" port=").append(host.port).append(" label=").append(host.label);
            if (includeRealNames) {
                out.append(" name=").append(host.realName);
            }
            out.append('\n');
        }
        out.append("\n== attempts ==\n");
        for (PathTestAttempt a : attempts) {
            out.append(lineOf(a)).append('\n');
        }
        out.append("\n== summary (answered N of M per host, profile and step) ==\n");
        List<Row> rows = summarize();
        // Kind and profile names come from the client (e.g. legacy_no_grease_no_4469_no_modern_extensions): size the
        // columns to them instead of breaking the table.
        int kindWidth = 8;
        int profileWidth = 16;
        for (Row row : rows) {
            kindWidth = Math.max(kindWidth, row.kind.length());
            profileWidth = Math.max(profileWidth, row.profile.length());
        }
        out.append(String.format(Locale.US, "%-12s %-8s %-" + kindWidth + "s %-" + profileWidth + "s %-12s %-9s %-4s %-4s %-4s %-6s %-7s %-6s %s%n",
                "host", "role", "kind", "profile", "step", "answered", "alert", "rst", "fin", "silent", "connfail",
                "other", "ttfb_ms(min/med/max)  verdict"));
        for (Row row : rows) {
            out.append(String.format(Locale.US, "%-12s %-8s %-" + kindWidth + "s %-" + profileWidth + "s %-12s %-9s %-4d %-4d %-4d %-6d %-7d %-6d %s  %s%n",
                    row.hostId, row.role, row.kind, row.profile, row.step, row.answered + "/" + row.total,
                    row.alerts, row.rst, row.fin, row.silent, row.connectFailed, row.other, row.ttfbText(),
                    row.verdict.isEmpty() ? "-" : row.verdict));
        }
        out.append("\n== verdicts ==\n");
        for (Row row : rows) {
            if (row.verdict.isEmpty()) {
                continue;
            }
            out.append(row.hostId).append(' ').append(row.kind).append('/').append(row.profile).append(": ")
                    .append(row.verdict).append(" - ").append(PathTestVerdict.explain(row.verdict)).append('\n');
        }
        return out.toString();
    }

    static String lineOf(PathTestAttempt a) {
        StringBuilder line = new StringBuilder(160);
        line.append(String.format(Locale.US, "t=+%.3fs", a.atMs / 1000.0));
        line.append(" host=").append(a.hostId);
        line.append(" role=").append(a.role);
        line.append(" kind=").append(a.kind);
        line.append(" profile=").append(a.profile);
        line.append(" step=").append(a.step);
        if (a.attempt > 0) {
            line.append(" try=").append(a.attempt).append('/').append(a.of);
        }
        line.append(" result=").append(a.result);
        line.append(" ms=").append(a.ms < 0 ? "-" : String.valueOf(a.ms));
        line.append(" tcp_ms=").append(a.tcpMs < 0 ? "-" : String.valueOf(a.tcpMs));
        if (!a.app.isEmpty()) {
            line.append(" app=").append(a.app);
        }
        if (!a.detail.isEmpty()) {
            line.append(" detail=").append(a.detail);
        }
        return line.toString();
    }

    // --------------------------------------------------------------------------------------------------- jsonl

    public synchronized String toJsonl() {
        StringBuilder out = new StringBuilder(8192);
        out.append("{\"type\":\"header\",\"format\":").append(FORMAT_VERSION)
                .append(",\"file\":").append(quote(fileName))
                .append(",\"started\":").append(quote(startedAtText))
                .append(",\"real_host_names\":").append(includeRealNames).append("}\n");
        out.append("{\"type\":\"environment\"");
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            out.append(',').append(quote(entry.getKey())).append(':').append(quote(entry.getValue()));
        }
        out.append("}\n");
        for (Host host : hosts) {
            out.append("{\"type\":\"host\",\"id\":").append(quote(host.id))
                    .append(",\"role\":").append(quote(host.role))
                    .append(",\"kind\":").append(quote(host.kind))
                    .append(",\"port\":").append(host.port)
                    .append(",\"label\":").append(quote(host.label));
            if (includeRealNames) {
                out.append(",\"name\":").append(quote(host.realName));
            }
            out.append("}\n");
        }
        for (PathTestAttempt a : attempts) {
            out.append("{\"type\":\"attempt\",\"t_ms\":").append(a.atMs)
                    .append(",\"host\":").append(quote(a.hostId))
                    .append(",\"role\":").append(quote(a.role))
                    .append(",\"kind\":").append(quote(a.kind))
                    .append(",\"profile\":").append(quote(a.profile))
                    .append(",\"step\":").append(quote(a.step))
                    .append(",\"try\":").append(a.attempt)
                    .append(",\"of\":").append(a.of)
                    .append(",\"result\":").append(quote(a.result))
                    .append(",\"ms\":").append(a.ms)
                    .append(",\"tcp_ms\":").append(a.tcpMs)
                    .append(",\"app\":").append(quote(a.app))
                    .append(",\"detail\":").append(quote(a.detail)).append("}\n");
        }
        for (Row row : summarize()) {
            out.append("{\"type\":\"summary\",\"host\":").append(quote(row.hostId))
                    .append(",\"role\":").append(quote(row.role))
                    .append(",\"kind\":").append(quote(row.kind))
                    .append(",\"profile\":").append(quote(row.profile))
                    .append(",\"step\":").append(quote(row.step))
                    .append(",\"answered\":").append(row.answered)
                    .append(",\"total\":").append(row.total)
                    .append(",\"alert\":").append(row.alerts)
                    .append(",\"rst\":").append(row.rst)
                    .append(",\"fin\":").append(row.fin)
                    .append(",\"silent\":").append(row.silent)
                    .append(",\"connect_failed\":").append(row.connectFailed)
                    .append(",\"other\":").append(row.other)
                    .append(",\"verdict\":").append(quote(row.verdict));
            if (!row.verdict.isEmpty()) {
                out.append(",\"explanation\":").append(quote(PathTestVerdict.explain(row.verdict)));
            }
            out.append("}\n");
        }
        return out.toString();
    }

    static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.append('"').toString();
    }
}
