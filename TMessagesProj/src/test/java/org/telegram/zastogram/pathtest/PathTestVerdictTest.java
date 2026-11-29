package org.telegram.zastogram.pathtest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The decision table of the verdict, on attempt lists shaped like the records the module was ordered for:
 * 2026-11-29 (the owner's phone: every TLS handshake to both entry nodes timed out, none succeeded), 2026-07-26
 * (a filtered network answered a Chromium-exact hello 3 times in 12 and the other profiles 12 in 12) and an
 * overloaded node (accept queue full: some attempts answered, the rest silent).
 */
public class PathTestVerdictTest {

    private static final String HOST = PathTestIds.hostId("front.invalid", 443);

    private static List<PathTestAttempt> attempts(String... results) {
        List<PathTestAttempt> list = new ArrayList<>();
        for (int i = 0; i < results.length; i++) {
            boolean connected = !PathTestAttempt.CONNECT_FAILED.equals(results[i]);
            list.add(new PathTestAttempt(i * 1500L, HOST, PathTestAttempt.ROLE_TARGET, "naive", "naive_chrome",
                    PathTestAttempt.STEP_REAL_CLIENT, i + 1, results.length, results[i],
                    PathTestAttempt.SERVER_HELLO.equals(results[i]) ? 80 : -1, connected ? 30 : -1, "", ""));
        }
        return list;
    }

    private static String[] repeat(String value, int count) {
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            out[i] = value;
        }
        return out;
    }

    @Test
    public void phone_2026_11_29_every_handshake_silent_is_silent_after_tcp() {
        assertEquals(PathTestVerdict.SILENT_AFTER_TCP,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.SILENT, 12)), false));
    }

    @Test
    public void all_answered_is_ok() {
        assertEquals(PathTestVerdict.OK,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.SERVER_HELLO, 12)), false));
    }

    @Test
    public void filtered_network_3_of_12_is_intermittent() {
        String[] results = repeat(PathTestAttempt.SILENT, 12);
        results[1] = PathTestAttempt.SERVER_HELLO;
        results[5] = PathTestAttempt.SERVER_HELLO;
        results[9] = PathTestAttempt.SERVER_HELLO;
        assertEquals(PathTestVerdict.INTERMITTENT, PathTestVerdict.judge(false, attempts(results), false));
    }

    @Test
    public void overloaded_node_mixed_silent_and_connect_failed_with_some_answers_is_intermittent() {
        String[] results = repeat(PathTestAttempt.CONNECT_FAILED, 12);
        results[0] = PathTestAttempt.SERVER_HELLO;
        results[4] = PathTestAttempt.SILENT;
        assertEquals(PathTestVerdict.INTERMITTENT, PathTestVerdict.judge(false, attempts(results), false));
    }

    @Test
    public void tcp_never_opens_is_tcp_blocked() {
        assertEquals(PathTestVerdict.TCP_BLOCKED,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.CONNECT_FAILED, 12)), false));
    }

    @Test
    public void dns_failure_wins_over_everything_else() {
        assertEquals(PathTestVerdict.DNS_FAILED, PathTestVerdict.judge(true, new ArrayList<PathTestAttempt>(), false));
    }

    @Test
    public void when_the_control_hosts_fail_too_the_node_is_not_blamed() {
        assertEquals(PathTestVerdict.CONTROL_ALSO_FAILS,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.SILENT, 12)), true));
        assertEquals(PathTestVerdict.CONTROL_ALSO_FAILS,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.CONNECT_FAILED, 12)), true));
        assertEquals(PathTestVerdict.CONTROL_ALSO_FAILS,
                PathTestVerdict.judge(true, new ArrayList<PathTestAttempt>(), true));
    }

    @Test
    public void alerts_and_resets_are_refused_not_silent() {
        String[] results = repeat(PathTestAttempt.RST, 12);
        results[3] = PathTestAttempt.ALERT;
        assertEquals(PathTestVerdict.REFUSED_AFTER_TCP, PathTestVerdict.judge(false, attempts(results), false));
        assertEquals(PathTestVerdict.REFUSED_AFTER_TCP,
                PathTestVerdict.judge(false, attempts(repeat(PathTestAttempt.FIN, 12)), false));
    }

    @Test
    public void silent_with_some_connect_failures_is_still_silent_after_tcp() {
        String[] results = repeat(PathTestAttempt.SILENT, 12);
        results[2] = PathTestAttempt.CONNECT_FAILED;
        assertEquals(PathTestVerdict.SILENT_AFTER_TCP, PathTestVerdict.judge(false, attempts(results), false));
    }

    @Test
    public void no_attempts_is_no_data() {
        assertEquals(PathTestVerdict.NO_DATA, PathTestVerdict.judge(false, new ArrayList<PathTestAttempt>(), false));
    }

    @Test
    public void every_verdict_has_a_plain_sentence() {
        String[] all = {PathTestVerdict.OK, PathTestVerdict.SILENT_AFTER_TCP, PathTestVerdict.TCP_BLOCKED,
                PathTestVerdict.DNS_FAILED, PathTestVerdict.CONTROL_ALSO_FAILS, PathTestVerdict.INTERMITTENT,
                PathTestVerdict.REFUSED_AFTER_TCP, PathTestVerdict.NO_DATA};
        for (String verdict : all) {
            assertTrue(verdict, PathTestVerdict.explain(verdict).length() > 30);
        }
    }
}
