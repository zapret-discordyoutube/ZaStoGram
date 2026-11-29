package org.telegram.zastogram.pathtest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PathTestReportTest {

    private static final String REAL_NAME = "x482.timama.example.invalid";

    private static PathTestReport sample(boolean realNames) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("app_version", "13.2.2");
        env.put("network", "wifi");
        env.put("timezone", "Europe/Moscow");
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host target = new PathTestReport.Host(REAL_NAME, 443, "naive", "target", "naive_entry_1");
        PathTestReport.Host control = new PathTestReport.Host("control.invalid", 443, "control", "control", "control_1");
        hosts.add(target);
        hosts.add(control);
        PathTestReport report = new PathTestReport("path-test-20261129-171500.txt", "2026-11-29T17:15:00+03:00",
                realNames, env, hosts);
        for (int i = 1; i <= 12; i++) {
            report.add(new PathTestAttempt(i * 1500L, target.id, "target", "naive", "naive_chrome", "real_client",
                    i, 12, i == 4 ? "server_hello" : "silent", i == 4 ? 91 : -1, 33, "", ""));
            report.add(new PathTestAttempt(i * 1500L + 10, control.id, "control", "control", "wss_chrome",
                    "real_client", i, 12, "server_hello", 60, 20, "", ""));
        }
        return report;
    }

    @Test
    public void masked_report_never_contains_the_real_host_name() {
        PathTestReport report = sample(false);
        assertFalse(report.toText().contains(REAL_NAME));
        assertFalse(report.toJsonl().contains(REAL_NAME));
        assertTrue(report.toText().contains(PathTestIds.hostId(REAL_NAME, 443)));
    }

    @Test
    public void real_names_appear_only_in_the_hosts_table_when_ticked() {
        PathTestReport report = sample(true);
        String text = report.toText();
        assertTrue(text.contains("name=" + REAL_NAME));
        int occurrences = text.split(java.util.regex.Pattern.quote(REAL_NAME), -1).length - 1;
        assertEquals("the name must not leak into attempt lines or the summary", 1, occurrences);
    }

    @Test
    public void summary_counts_answered_n_of_12_and_gives_an_intermittent_verdict() {
        String text = sample(false).toText();
        assertTrue(text, text.contains("1/12"));
        assertTrue(text, text.contains(PathTestVerdict.INTERMITTENT));
    }

    @Test
    public void a_target_with_zero_answers_next_to_failing_controls_gets_control_also_fails() {
        Map<String, String> env = new LinkedHashMap<>();
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host target = new PathTestReport.Host(REAL_NAME, 443, "naive", "target", "naive_entry_1");
        PathTestReport.Host control = new PathTestReport.Host("control.invalid", 443, "control", "control", "control_1");
        hosts.add(target);
        hosts.add(control);
        PathTestReport report = new PathTestReport("f.txt", "now", false, env, hosts);
        for (int i = 1; i <= 12; i++) {
            report.add(new PathTestAttempt(i, target.id, "target", "naive", "naive_chrome", "real_client", i, 12,
                    "silent", -1, 30, "", ""));
            report.add(new PathTestAttempt(i, control.id, "control", "control", "wss_chrome", "real_client", i, 12,
                    "silent", -1, 30, "", ""));
        }
        assertTrue(report.toText().contains(PathTestVerdict.CONTROL_ALSO_FAILS));
    }

    @Test
    public void a_dns_failure_is_reported_as_dns_failed() {
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host target = new PathTestReport.Host(REAL_NAME, 443, "naive", "target", "naive_entry_1");
        hosts.add(target);
        PathTestReport report = new PathTestReport("f.txt", "now", false, new LinkedHashMap<String, String>(), hosts);
        report.add(new PathTestAttempt(5, target.id, "target", "naive", "naive_chrome", "dns", 0, 0, "failed", 5000,
                -1, "", "unknown_host"));
        report.add(new PathTestAttempt(6, target.id, "target", "naive", "naive_chrome", "real_client", 1, 1,
                "connect_failed", -1, -1, "", "no_address"));
        assertTrue(report.toText().contains(PathTestVerdict.DNS_FAILED));
    }

    @Test
    public void a_secret_shaped_detail_is_redacted_before_it_reaches_the_file() {
        String hexSecret = "ee0123456789abcdef0123456789abcdef";
        String base64Secret = "7tiyalcnhmpyxd3z0y2sxyzrptq";
        PathTestAttempt a = new PathTestAttempt(1, PathTestIds.hostId("a.invalid", 443), "target", "naive",
                "naive_chrome", "real_client", 1, 1, "silent", -1, 1, hexSecret, base64Secret);
        assertEquals("redacted", a.app);
        assertEquals("redacted", a.detail);
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport report = new PathTestReport("f.txt", "now", false, new LinkedHashMap<String, String>(), hosts);
        report.add(a);
        assertFalse(report.toText().contains(hexSecret));
        assertFalse(report.toJsonl().contains(base64Secret));
    }

    @Test
    public void real_diagnostic_words_survive_the_token_filter() {
        String[] words = {"wss_tcp_connect_failed", "naive_tunnel_refused", "tunnel_refused", "status=407",
                "unrecognized_response_after_client_hello", "tls_alert_after_client_hello", "naive_peer_closed",
                "wss_http_upgrade_failed", "chrome_modern", "android_okhttp", "firefox_android"};
        for (String word : words) {
            assertEquals(word, PathTestIds.safeToken(word));
        }
    }

    @Test
    public void environment_values_are_reduced_to_plain_text() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("device", "Pixel 7 \n<script>");
        PathTestReport report = new PathTestReport("f.txt", "now", false, env, new ArrayList<PathTestReport.Host>());
        String text = report.toText();
        assertFalse(text.contains("<script>"));
        assertTrue(text, text.contains("device=Pixel 7 ??script?"));
    }

    /** A real run (2026-11-29, emulator) had a client profile this long; it used to push the table out of line. */
    @Test
    public void long_client_profile_names_keep_the_summary_table_aligned() {
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host target = new PathTestReport.Host(REAL_NAME, 443, "faketls", "target", "faketls_entry_1");
        hosts.add(target);
        PathTestReport report = new PathTestReport("f.txt", "now", false, new LinkedHashMap<String, String>(), hosts);
        String longProfile = "legacy_no_grease_no_4469_no_modern_extensions";
        for (String profile : new String[]{"yandex", longProfile}) {
            report.add(new PathTestAttempt(1, target.id, "target", "faketls", profile, "real_client", 1, 1,
                    "server_hello", 3, 1, "", ""));
        }
        String[] lines = report.toText().split("\n");
        int header = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("host ")) {
                header = i;
            }
        }
        int stepColumn = lines[header].indexOf("step");
        assertTrue(stepColumn > 0);
        assertTrue(lines[header + 1], lines[header + 1].substring(stepColumn).startsWith("real_client"));
        assertTrue(lines[header + 2], lines[header + 2].substring(stepColumn).startsWith("real_client"));
    }

    /** Worker threads finish in any order; a real desktop run printed the rows of two hosts interleaved. */
    @Test
    public void summary_rows_follow_the_hosts_table_whatever_order_the_workers_finish_in() {
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host first = new PathTestReport.Host("a.example.invalid", 443, "naive", "target", "naive_entry_1");
        PathTestReport.Host second = new PathTestReport.Host("b.example.invalid", 443, "control", "control", "control_1");
        hosts.add(first);
        hosts.add(second);
        PathTestReport report = new PathTestReport("f.txt", "now", false, new LinkedHashMap<String, String>(), hosts);
        report.add(new PathTestAttempt(1, second.id, "control", "control", "wss_chrome", "platform_tls", 1, 1,
                "server_hello", 5, 1, "", ""));
        report.add(new PathTestAttempt(2, first.id, "target", "naive", "naive_chrome", "platform_tls", 1, 1,
                "server_hello", 5, 1, "", ""));
        report.add(new PathTestAttempt(3, second.id, "control", "control", "wss_chrome", "real_client", 1, 1,
                "server_hello", 5, 1, "", ""));
        report.add(new PathTestAttempt(4, first.id, "target", "naive", "naive_chrome", "real_client", 1, 1,
                "server_hello", 5, 1, "", ""));
        List<PathTestReport.Row> rows = report.summarize();
        assertEquals(4, rows.size());
        assertEquals(first.id + "/real_client", rows.get(0).hostId + "/" + rows.get(0).step);
        assertEquals(first.id + "/platform_tls", rows.get(1).hostId + "/" + rows.get(1).step);
        assertEquals(second.id + "/real_client", rows.get(2).hostId + "/" + rows.get(2).step);
        assertEquals(second.id + "/platform_tls", rows.get(3).hostId + "/" + rows.get(3).step);
    }

    @Test
    public void host_id_is_stable_case_insensitive_and_port_sensitive() {
        assertEquals(PathTestIds.hostId("Front.Example", 443), PathTestIds.hostId("front.example", 443));
        assertFalse(PathTestIds.hostId("front.example", 443).equals(PathTestIds.hostId("front.example", 8443)));
        assertTrue(PathTestIds.hostId("front.example", 443).matches("ep-[0-9a-f]{8}"));
    }

    @Test
    public void jsonl_has_one_object_per_line_and_a_summary_for_each_row() {
        String[] lines = sample(false).toJsonl().split("\n");
        int attempts = 0;
        int summaries = 0;
        for (String line : lines) {
            assertTrue(line, line.startsWith("{") && line.endsWith("}"));
            if (line.contains("\"type\":\"attempt\"")) {
                attempts++;
            }
            if (line.contains("\"type\":\"summary\"")) {
                summaries++;
            }
        }
        assertEquals(24, attempts);
        assertEquals(2, summaries);
    }
}
