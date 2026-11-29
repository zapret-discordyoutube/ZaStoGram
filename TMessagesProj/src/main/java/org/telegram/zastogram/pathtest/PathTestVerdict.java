package org.telegram.zastogram.pathtest;

import java.util.List;

/**
 * Turns the attempts against one host (one profile) into a verdict a person, or an AI, can act on.
 *
 * Pure logic with no I/O: the whole decision table is covered by JVM unit tests on attempt lists that follow the real
 * field cases (the 2026-11-29 silent fronts, an overloaded accept queue, a dead network).
 */
public final class PathTestVerdict {

    public static final String OK = "ok";
    /** TCP opens, the hello goes out, nothing ever comes back: a filter or a dead front. */
    public static final String SILENT_AFTER_TCP = "silent_after_tcp";
    /** TCP never opens to this host while other hosts work. */
    public static final String TCP_BLOCKED = "tcp_blocked";
    public static final String DNS_FAILED = "dns_failed";
    /** The control hosts fail too: the network is down or whitelisted, the node is not to blame. */
    public static final String CONTROL_ALSO_FAILS = "control_also_fails";
    /** Some answers and some not: overload (accept queue) or a rule that only sometimes matches. */
    public static final String INTERMITTENT = "intermittent";
    /** The server answers every time, but with an alert, a reset or a close instead of a hello. */
    public static final String REFUSED_AFTER_TCP = "refused_after_tcp";
    public static final String NO_DATA = "no_data";

    private PathTestVerdict() {
    }

    /**
     * @param dnsFailed       name resolution produced no address for this host
     * @param realClient      the real-client attempts for ONE host and ONE profile
     * @param controlsAllFail the control hosts were tried and none of them answered
     */
    public static String judge(boolean dnsFailed, List<PathTestAttempt> realClient, boolean controlsAllFail) {
        if (dnsFailed) {
            return controlsAllFail ? CONTROL_ALSO_FAILS : DNS_FAILED;
        }
        int total = 0;
        int answered = 0;
        int connected = 0;
        int silent = 0;
        for (PathTestAttempt attempt : realClient) {
            if (!PathTestAttempt.STEP_REAL_CLIENT.equals(attempt.step)) {
                continue;
            }
            total++;
            if (!PathTestAttempt.CONNECT_FAILED.equals(attempt.result)) {
                connected++;
            }
            if (PathTestAttempt.SERVER_HELLO.equals(attempt.result)) {
                answered++;
            } else if (PathTestAttempt.SILENT.equals(attempt.result)) {
                silent++;
            }
        }
        if (total == 0) {
            return NO_DATA;
        }
        if (answered == total) {
            return OK;
        }
        if (answered > 0) {
            return INTERMITTENT;
        }
        if (controlsAllFail) {
            return CONTROL_ALSO_FAILS;
        }
        if (connected == 0) {
            return TCP_BLOCKED;
        }
        return silent == connected ? SILENT_AFTER_TCP : REFUSED_AFTER_TCP;
    }

    /** One plain sentence per verdict, written for the person who reads the log and for the AI that gets it. */
    public static String explain(String verdict) {
        switch (verdict) {
            case OK:
                return "Every attempt got a TLS answer from the server: the path to this host works.";
            case SILENT_AFTER_TCP:
                return "TCP connects, the client hello goes out, and the server never answers. The host is silent "
                        + "to this client from this network: a filter on this path or a dead front.";
            case TCP_BLOCKED:
                return "TCP never connects to this host, while the control hosts do. The address is blocked or "
                        + "down on this network.";
            case DNS_FAILED:
                return "The name does not resolve on this network, while the control hosts do.";
            case CONTROL_ALSO_FAILS:
                return "The control hosts fail too. The network itself is unusable or whitelisted; this result says "
                        + "nothing about the host.";
            case INTERMITTENT:
                return "Some attempts were answered and some were not. That points to an overloaded node (full "
                        + "accept queue) or a rule that only sometimes matches; the per-attempt lines show the "
                        + "pattern over time.";
            case REFUSED_AFTER_TCP:
                return "The server answers every time, but with a TLS alert, a reset or a close instead of a hello: "
                        + "it refuses this client rather than being silent.";
            default:
                return "No attempts were recorded for this host.";
        }
    }
}
