package org.telegram.zastogram.pathtest;

/**
 * The answer of one native attempt: {@code class=...;tcp_ms=...;ttfb_ms=...;total_ms=...;app=...;detail=...}.
 * Pure parsing, no Android classes, so it is unit-tested on the JVM against lines the native probe really printed.
 */
public final class PathTestNativeResult {

    public final String cls;
    public final long tcpMs;
    public final long ttfbMs;
    public final long totalMs;
    public final String app;
    public final String detail;

    private PathTestNativeResult(String cls, long tcpMs, long ttfbMs, long totalMs, String app, String detail) {
        this.cls = cls;
        this.tcpMs = tcpMs;
        this.ttfbMs = ttfbMs;
        this.totalMs = totalMs;
        this.app = app;
        this.detail = detail;
    }

    /** A line the native side could not produce (null, empty, garbled) counts as a failed attempt, not a crash. */
    public static PathTestNativeResult parse(String line) {
        String cls = PathTestAttempt.OTHER;
        String app = "";
        String detail = "native_no_answer";
        long tcp = -1;
        long ttfb = -1;
        long total = 0;
        if (line != null && !line.isEmpty()) {
            detail = "";
            for (String part : line.split(";")) {
                int eq = part.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = part.substring(0, eq);
                String value = part.substring(eq + 1);
                switch (key) {
                    case "class":
                        cls = value;
                        break;
                    case "tcp_ms":
                        tcp = toLong(value, -1);
                        break;
                    case "ttfb_ms":
                        ttfb = toLong(value, -1);
                        break;
                    case "total_ms":
                        total = toLong(value, 0);
                        break;
                    case "app":
                        app = value;
                        break;
                    case "detail":
                        detail = value;
                        break;
                    default:
                        break;
                }
            }
        }
        return new PathTestNativeResult(cls, tcp, ttfb, total, app, detail);
    }

    private static long toLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
