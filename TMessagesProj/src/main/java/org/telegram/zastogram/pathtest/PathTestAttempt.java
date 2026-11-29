package org.telegram.zastogram.pathtest;

/**
 * One line of the "Check connection" log: one step of one attempt against one host.
 *
 * Every text field is a closed-vocabulary token (see {@link PathTestIds#safeToken}); the constructor enforces it, so
 * nothing free-form (and therefore no secret) can be carried by an attempt.
 */
public final class PathTestAttempt {

    // steps
    public static final String STEP_DNS = "dns";
    public static final String STEP_TCP = "tcp";
    /** The real client code: wss::Socket / naive::Socket handshake, or the FakeTLS ClientHello of a profile. */
    public static final String STEP_REAL_CLIENT = "real_client";
    /** The platform TLS stack (Conscrypt) to the same host: a second opinion, not a fingerprint of ours. */
    public static final String STEP_PLATFORM_TLS = "platform_tls";

    // answers of the real-client step (what the first bytes from the server were)
    public static final String SERVER_HELLO = "server_hello";
    public static final String ALERT = "alert";
    public static final String RST = "rst";
    public static final String FIN = "fin";
    public static final String SILENT = "silent";
    public static final String CONNECT_FAILED = "connect_failed";
    /** Bytes came back but they are not TLS (an HTTP error page, a banner). */
    public static final String OTHER = "other";
    // answers of the plain steps
    public static final String OK = "ok";
    public static final String FAILED = "failed";

    // roles
    public static final String ROLE_TARGET = "target";
    public static final String ROLE_CONTROL = "control";

    public final long atMs;
    public final String hostId;
    public final String role;
    public final String kind;
    public final String profile;
    public final String step;
    /** 1-based number of the attempt, 0 for steps that run once (dns, tcp). */
    public final int attempt;
    public final int of;
    public final String result;
    /** Time to the first byte from the server, or the duration of a plain step. -1 when there was none. */
    public final long ms;
    /** TCP connect time of this attempt, -1 when it never connected. */
    public final long tcpMs;
    /** What happened after TLS (a refused tunnel, an upgrade), empty when not applicable. */
    public final String app;
    public final String detail;

    public PathTestAttempt(long atMs, String hostId, String role, String kind, String profile, String step,
                           int attempt, int of, String result, long ms, long tcpMs, String app, String detail) {
        this.atMs = atMs;
        this.hostId = hostId != null && hostId.matches("ep-[0-9a-f]{8}") ? hostId : "ep-unknown";
        this.role = PathTestIds.safeToken(role);
        this.kind = PathTestIds.safeToken(kind);
        this.profile = PathTestIds.safeToken(profile);
        this.step = PathTestIds.safeToken(step);
        this.attempt = attempt;
        this.of = of;
        this.result = PathTestIds.safeToken(result);
        this.ms = ms;
        this.tcpMs = tcpMs;
        this.app = PathTestIds.safeToken(app);
        this.detail = PathTestIds.safeToken(detail);
    }

    public boolean isAnswered() {
        return SERVER_HELLO.equals(result) || OK.equals(result);
    }
}
