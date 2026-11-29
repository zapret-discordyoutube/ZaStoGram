package org.telegram.zastogram.pathtest;

import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the report of a fixed, hand-checkable run (a silent Naive entry, a FakeTLS entry that answers 3 of 12 on one
 * profile, two answering controls) as golden files. The desktop client has a C++ port of this module; its test
 * reproduces these files byte for byte, which is what keeps the two apps' logs (and host ids) comparable.
 *
 * Usage: java GoldenSample OUT_DIR   (not a JUnit test; kept next to the tests that use the same sample)
 */
public final class GoldenSample {

    public static PathTestReport build(boolean realNames) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("app", "golden");
        env.put("network_type", "wifi");
        env.put("timezone", "Europe/Moscow");
        List<PathTestReport.Host> hosts = new ArrayList<>();
        PathTestReport.Host naive = new PathTestReport.Host("silent.front.invalid", 443, "naive", "target", "naive_entry_1");
        PathTestReport.Host tls = new PathTestReport.Host("relay.front.invalid", 8443, "faketls", "target", "faketls_entry_2");
        PathTestReport.Host control = new PathTestReport.Host("control.invalid", 443, "control", "control", "control_1");
        hosts.add(naive);
        hosts.add(tls);
        hosts.add(control);
        PathTestReport report = new PathTestReport("path-test-20261129-171500.txt", "2026-11-29T17:15:00+0300",
                realNames, env, hosts);
        report.add(new PathTestAttempt(3, naive.id, "target", "naive", "platform", "dns", 0, 0, "ok", 12, -1, "", "addresses=2"));
        report.add(new PathTestAttempt(15, naive.id, "target", "naive", "platform", "tcp", 0, 0, "ok", 31, -1, "", ""));
        for (int i = 1; i <= 12; i++) {
            long t = 100 + i * 1500L;
            report.add(new PathTestAttempt(t, naive.id, "target", "naive", "naive_chrome", "real_client", i, 12, "silent", -1, 31, "", "no_answer"));
            boolean answered = i == 2 || i == 7 || i == 11;
            report.add(new PathTestAttempt(t + 40, tls.id, "target", "faketls", "yandex", "real_client", i, 12,
                    answered ? "server_hello" : "silent", answered ? 88 + i : -1, 30, "", answered ? "" : "no_answer"));
            report.add(new PathTestAttempt(t + 80, tls.id, "target", "faketls", "firefox", "real_client", i, 12,
                    "server_hello", 70 + i, 29, "", ""));
            report.add(new PathTestAttempt(t + 120, control.id, "control", "control", "wss_chrome", "real_client", i, 12,
                    "server_hello", 55, 18, "upgrade_refused", "wss_http_upgrade_failed"));
            report.add(new PathTestAttempt(t + 160, naive.id, "target", "naive", "conscrypt", "platform_tls", i, 12,
                    i % 2 == 0 ? "ok" : "silent", i % 2 == 0 ? 120 : -1, -1, "", i % 2 == 0 ? "" : "no_answer"));
        }
        report.setFinishedNote("complete");
        return report;
    }

    public static void main(String[] args) throws Exception {
        write(args[0] + "/golden_masked.txt", build(false).toText());
        write(args[0] + "/golden_masked.jsonl", build(false).toJsonl());
        write(args[0] + "/golden_names.txt", build(true).toText());
        System.out.println(PathTestIds.hostId("front.example", 443) + " " + PathTestIds.hostId("FRONT.example", 443));
    }

    private static void write(String path, String content) throws Exception {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
