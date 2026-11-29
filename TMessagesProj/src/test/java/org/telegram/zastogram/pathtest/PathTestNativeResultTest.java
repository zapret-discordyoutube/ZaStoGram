package org.telegram.zastogram.pathtest;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Lines copied from a real run of the native probe (tgnet/pathtest/test/run_pathtest_host_test.sh) against the real
 * WssSocket.cpp and local servers, 2026-11-29: they are the contract between the C++ probe and this module.
 */
public class PathTestNativeResultTest {

    @Test
    public void tls_up_with_refused_upgrade() {
        PathTestNativeResult r = PathTestNativeResult.parse(
                "class=server_hello;tcp_ms=0;ttfb_ms=1;total_ms=1;app=upgrade_refused;detail=wss_http_upgrade_failed");
        assertEquals("server_hello", r.cls);
        assertEquals(0, r.tcpMs);
        assertEquals(1, r.ttfbMs);
        assertEquals("upgrade_refused", r.app);
        assertEquals("wss_http_upgrade_failed", r.detail);
    }

    @Test
    public void silent_after_tcp() {
        PathTestNativeResult r = PathTestNativeResult.parse(
                "class=silent;tcp_ms=0;ttfb_ms=-1;total_ms=4000;app=;detail=no_answer");
        assertEquals("silent", r.cls);
        assertEquals(-1, r.ttfbMs);
        assertEquals(4000, r.totalMs);
        assertEquals("", r.app);
        assertEquals("no_answer", r.detail);
    }

    @Test
    public void refused_connect() {
        PathTestNativeResult r = PathTestNativeResult.parse(
                "class=connect_failed;tcp_ms=-1;ttfb_ms=-1;total_ms=0;app=;detail=refused");
        assertEquals("connect_failed", r.cls);
        assertEquals(-1, r.tcpMs);
        assertEquals("refused", r.detail);
    }

    @Test
    public void every_answer_class_round_trips() {
        String[] classes = {"server_hello", "alert", "rst", "fin", "silent", "connect_failed", "other"};
        for (String cls : classes) {
            assertEquals(cls, PathTestNativeResult.parse("class=" + cls + ";tcp_ms=3;ttfb_ms=4;total_ms=5;app=;detail=")
                    .cls);
        }
    }

    @Test
    public void garbage_is_a_failed_attempt_not_a_crash() {
        assertEquals("other", PathTestNativeResult.parse(null).cls);
        assertEquals("native_no_answer", PathTestNativeResult.parse("").detail);
        assertEquals("other", PathTestNativeResult.parse("not a result").cls);
        assertEquals(-1, PathTestNativeResult.parse("class=silent;tcp_ms=abc").tcpMs);
    }
}
