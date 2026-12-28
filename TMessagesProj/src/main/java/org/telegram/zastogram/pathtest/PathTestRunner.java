package org.telegram.zastogram.pathtest;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ProxyEndpointKey;
import org.telegram.messenger.SharedConfig;
import org.telegram.utils.proxy.ProxySettings;

import java.io.File;
import java.io.FileOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.SNIHostName;

/**
 * The "Check connection" module: for every proxy of the list, the official WSS route and two control hosts it runs
 * the REAL client code (tgnet/pathtest: the wss/naive sockets and the FakeTLS hello composer of ConnectionSocket)
 * {@link #ATTEMPTS} times, {@link #INTERVAL_MS} apart, and writes ONE log:
 * {@code path-test-YYYYMMDD-HHMMSS.txt} (+ a JSONL twin) into the logs directory, from where the existing logs
 * screen and its zip export pick it up.
 *
 * What it never touches: the proxy secret, user name, password, tokens, account data. The FakeTLS hello is keyed with
 * a random key, the Naive probe uses throw-away credentials, and only the cover domain of a secret is read (through
 * {@link ProxyEndpointKey#fakeTlsDomain}). Hosts are written as masked ids unless the person ticks real names.
 */
public final class PathTestRunner {

    public static final int ATTEMPTS = 12;
    public static final long INTERVAL_MS = 1500;
    static final int TLS_TIMEOUT_MS = 5000;
    static final int AFTER_TLS_MS = 2500;
    static final int MAX_PROXIES = 6;
    static final int OFFICIAL_DC = 2;
    /** Hosts that answer everywhere a person can browse; one Russian, one global (a whitelist passes only the first). */
    static final String[] CONTROL_HOSTS = {"ya.ru", "www.cloudflare.com"};

    public interface Listener {
        void onProgress(int percent);

        void onDone(File text, File jsonl);

        void onFailed(String reason);
    }

    private static volatile PathTestRunner running;

    public static boolean isRunning() {
        return running != null;
    }

    /**
     * Stealth rule (owner, 2026-11-29): by default ONE server, the one in use (or the official WSS route when no proxy
     * is in use). {@code allServers} is an explicit tick: every proxy of the list, one at a time with a random 10-20 s
     * pause, so the provider never sees the whole list at once.
     */
    public static synchronized PathTestRunner start(boolean realNames, boolean allServers, Listener listener) {
        if (running != null) {
            return null;
        }
        PathTestRunner runner = new PathTestRunner(realNames, allServers, listener);
        running = runner;
        Thread thread = new Thread(runner::runSafely, "path-test");
        thread.setDaemon(true);
        thread.start();
        return runner;
    }

    private final boolean realNames;
    private final boolean allServers;
    private final Listener listener;
    private volatile boolean cancelled;
    private long startedAt;
    private PathTestReport report;
    private final AtomicInteger doneSteps = new AtomicInteger();
    private volatile int totalSteps = 1;

    private PathTestRunner(boolean realNames, boolean allServers, Listener listener) {
        this.realNames = realNames;
        this.allServers = allServers;
        this.listener = listener;
    }

    public void cancel() {
        cancelled = true;
    }

    // ------------------------------------------------------------------------------------------------- targets

    private static final class Profile {
        final String name;
        final int kind;
        final int id;

        Profile(String name, int kind, int id) {
            this.name = PathTestIds.safeToken(name);
            this.kind = kind;
            this.id = id;
        }
    }

    private static final class Target {
        final String host;       // real name; only ever written when the person ticked it
        final int port;
        final String role;
        final String kind;
        final String label;
        final String sni;        // the name the hello is aimed at (FakeTLS cover domain, proxy host, control host)
        final List<Profile> profiles = new ArrayList<>();
        PathTestReport.Host reportHost;
        String address;          // numeric address the probes dial
        boolean dnsOk;

        Target(String host, int port, String role, String kind, String label, String sni) {
            this.host = host;
            this.port = port;
            this.role = role;
            this.kind = kind;
            this.label = label;
            this.sni = sni;
        }
    }

    private List<Target> buildTargets() {
        List<Target> targets = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        String profileList = "";
        try {
            profileList = PathTestNative.native_fakeTlsProfiles();
        } catch (Throwable e) {
            FileLog.e(e);
        }
        int index = 0;
        List<SharedConfig.ProxyInfo> proxies = new ArrayList<>();
        if (allServers) {
            proxies.addAll(SharedConfig.proxyList);
        } else if (SharedConfig.isProxyEnabled() && SharedConfig.currentProxy != null) {
            proxies.add(SharedConfig.currentProxy);
        }
        for (SharedConfig.ProxyInfo info : proxies) {
            if (targets.size() >= MAX_PROXIES) {
                break;
            }
            ProxySettings settings = info.settings;
            String host = settings.getAddress();
            int port = settings.getPort();
            if (host == null || host.isEmpty() || seen.contains(host.toLowerCase(Locale.ROOT) + ":" + port)) {
                continue;
            }
            seen.add(host.toLowerCase(Locale.ROOT) + ":" + port);
            index++;
            Target target;
            switch (settings.getType()) {
                case NAIVE:
                    target = new Target(host, port, PathTestAttempt.ROLE_TARGET, "naive", "naive_entry_" + index, host);
                    target.profiles.add(new Profile("naive_chrome", PathTestNative.KIND_NAIVE, 0));
                    break;
                case MTPROTO: {
                    // Only the cover domain of the secret is read; the key stays inside ProxyEndpointKey.
                    String domain = ProxyEndpointKey.fakeTlsDomain(settings.getSecret());
                    if (domain.isEmpty()) {
                        target = new Target(host, port, PathTestAttempt.ROLE_TARGET, "mtproto_plain",
                                "mtproto_entry_" + index, host);
                    } else {
                        target = new Target(host, port, PathTestAttempt.ROLE_TARGET, "faketls",
                                "faketls_entry_" + index, domain);
                        addFakeTlsProfiles(target, profileList);
                    }
                    break;
                }
                case WEB:
                    target = new Target(host, port, PathTestAttempt.ROLE_TARGET, "web", "web_entry_" + index, host);
                    break;
                default:
                    target = new Target(host, port, PathTestAttempt.ROLE_TARGET, "socks5", "socks5_entry_" + index, host);
                    break;
            }
            targets.add(target);
        }
        // The WSS route is what the client uses when no proxy is in use; with a proxy selected it is not on the path.
        if (SharedConfig.wssTransportEnabled && (allServers || proxies.isEmpty())) {
            try {
                String[] route = PathTestNative.native_describeOfficial(OFFICIAL_DC).split("\\|");
                if (route.length == 4 && !seen.contains(route[0].toLowerCase(Locale.ROOT) + ":" + route[1])) {
                    Target target = new Target(route[0], Integer.parseInt(route[1]), PathTestAttempt.ROLE_TARGET,
                            "wss_" + route[3], "wss_official_dc" + OFFICIAL_DC, route[2]);
                    if (!"direct".equals(route[3])) {
                        target.profiles.add(new Profile("wss_chrome", PathTestNative.KIND_WSS_OFFICIAL, OFFICIAL_DC));
                    }
                    targets.add(target);
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        int control = 0;
        for (String host : CONTROL_HOSTS) {
            control++;
            Target target = new Target(host, 443, PathTestAttempt.ROLE_CONTROL, "control", "control_" + control, host);
            target.profiles.add(new Profile("wss_chrome", PathTestNative.KIND_CONTROL, 0));
            targets.add(target);
        }
        return targets;
    }

    /** "default=3;1:firefox:0,2:android_chrome:1,...": every profile the client has, not one of our own. */
    private static void addFakeTlsProfiles(Target target, String profileList) {
        int semicolon = profileList.indexOf(';');
        if (semicolon < 0) {
            return;
        }
        for (String entry : profileList.substring(semicolon + 1).split(",")) {
            String[] parts = entry.split(":");
            if (parts.length != 3) {
                continue;
            }
            try {
                target.profiles.add(new Profile(parts[1], PathTestNative.KIND_FAKETLS, Integer.parseInt(parts[0])));
            } catch (NumberFormatException ignore) {
            }
        }
    }

    // ----------------------------------------------------------------------------------------------------- run

    private void runSafely() {
        try {
            run();
        } catch (Throwable e) {
            FileLog.e(e);
            if (listener != null) {
                listener.onFailed("error");
            }
        } finally {
            running = null;
        }
    }

    private void run() throws Exception {
        startedAt = System.currentTimeMillis();
        List<Target> targets = buildTargets();
        List<PathTestReport.Host> hosts = new ArrayList<>();
        for (Target target : targets) {
            target.reportHost = new PathTestReport.Host(target.host, target.port, target.kind, target.role, target.label);
            hosts.add(target.reportHost);
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(startedAt));
        String fileName = "path-test-" + stamp + ".txt";
        report = new PathTestReport(fileName, isoTime(startedAt), realNames, collectEnvironment(), hosts);

        int total = 0;
        for (Target target : targets) {
            total += 2;  // dns + tcp
            total += target.profiles.size() * ATTEMPTS;
            if (hasTls(target)) {
                total += ATTEMPTS;  // platform TLS
            }
        }
        totalSteps = Math.max(1, total);

        // Stealth rule (owner, 2026-11-29): one server at a time, a random 10-20 s pause between two servers, the
        // controls (not the user's servers) ride along with the first one. Nothing resolves or connects to a later
        // server before its turn.
        List<List<Target>> windows = new ArrayList<>();
        for (Target target : targets) {
            if (!PathTestAttempt.ROLE_CONTROL.equals(target.role)) {
                List<Target> window = new ArrayList<>();
                window.add(target);
                windows.add(window);
            }
        }
        if (windows.isEmpty()) {
            windows.add(new ArrayList<>());
        }
        for (Target target : targets) {
            if (PathTestAttempt.ROLE_CONTROL.equals(target.role)) {
                windows.get(0).add(target);
            }
        }
        for (int i = 0; i < windows.size() && !cancelled; i++) {
            if (i > 0) {
                long pause = 10000L + java.util.concurrent.ThreadLocalRandom.current().nextLong(10001L);
                for (long waited = 0; waited < pause && !cancelled; waited += 100) {
                    sleep(100);
                }
                if (cancelled) {
                    break;
                }
            }
            runWindow(windows.get(i));
        }

        report.setFinishedNote(cancelled ? "cancelled" : "complete");
        File dir = AndroidUtilities.getLogsDir();
        if (dir == null) {
            dir = ApplicationLoader.applicationContext.getCacheDir();
        }
        File text = new File(dir, fileName);
        File jsonl = new File(dir, fileName.replace(".txt", ".jsonl"));
        write(text, report.toText());
        write(jsonl, report.toJsonl());
        if (listener != null) {
            listener.onProgress(100);
            listener.onDone(text, jsonl);
        }
    }

    /** One window = one server (plus, in the first window, the controls): DNS, plain TCP, then the probes. */
    private void runWindow(List<Target> window) throws InterruptedException {
        for (Target target : window) {
            if (cancelled) {
                break;
            }
            resolve(target);
            plainTcp(target);
        }

        // One worker per (host, profile) plus one platform-TLS worker per TLS host, staggered so that a host with
        // several profiles is not hit by all of them in the same instant.
        ExecutorService pool = Executors.newFixedThreadPool(16);
        int stagger = 0;
        for (final Target target : window) {
            if (!target.dnsOk) {
                for (Profile profile : target.profiles) {
                    report.add(new PathTestAttempt(elapsed(), target.reportHost.id, target.role, target.kind,
                            profile.name, PathTestAttempt.STEP_REAL_CLIENT, 1, 1, PathTestAttempt.CONNECT_FAILED, -1, -1,
                            "", "no_address"));
                    step(ATTEMPTS);
                }
                if (hasTls(target)) {
                    step(ATTEMPTS);
                }
                continue;
            }
            for (final Profile profile : target.profiles) {
                final long delay = 200L * stagger++;
                pool.execute(() -> {
                    sleep(delay);
                    realClientAttempts(target, profile);
                });
            }
            if (hasTls(target)) {
                final long delay = 200L * stagger++;
                pool.execute(() -> {
                    sleep(delay);
                    platformTlsAttempts(target);
                });
            }
        }
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.MINUTES);
    }

    private static boolean hasTls(Target target) {
        for (Profile profile : target.profiles) {
            if (profile.kind != 0) {
                return true;
            }
        }
        return false;
    }

    private void step(int count) {
        int done = doneSteps.addAndGet(count);
        if (listener != null) {
            listener.onProgress(Math.min(99, done * 100 / totalSteps));
        }
    }

    private long elapsed() {
        return System.currentTimeMillis() - startedAt;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------------------------------------- the steps

    private void resolve(Target target) {
        long at = elapsed();
        long begin = System.nanoTime();
        try {
            InetAddress[] all = InetAddress.getAllByName(target.host);
            InetAddress chosen = all[0];
            for (InetAddress candidate : all) {
                if (candidate instanceof Inet4Address) {
                    chosen = candidate;
                    break;
                }
            }
            target.address = chosen.getHostAddress();
            target.dnsOk = true;
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, "platform",
                    PathTestAttempt.STEP_DNS, 0, 0, PathTestAttempt.OK, (System.nanoTime() - begin) / 1000000, -1, "",
                    "addresses=" + Math.min(all.length, 99)));
        } catch (Exception e) {
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, "platform",
                    PathTestAttempt.STEP_DNS, 0, 0, PathTestAttempt.FAILED, (System.nanoTime() - begin) / 1000000, -1, "",
                    "unknown_host"));
        }
        step(1);
    }

    private void plainTcp(Target target) {
        if (!target.dnsOk) {
            step(1);
            return;
        }
        long at = elapsed();
        long begin = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.address, target.port), 5000);
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, "platform",
                    PathTestAttempt.STEP_TCP, 0, 0, PathTestAttempt.OK, (System.nanoTime() - begin) / 1000000, -1, "", ""));
        } catch (Exception e) {
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, "platform",
                    PathTestAttempt.STEP_TCP, 0, 0, PathTestAttempt.FAILED, (System.nanoTime() - begin) / 1000000, -1, "",
                    connectDetail(e)));
        }
        step(1);
    }

    static String connectDetail(Exception e) {
        if (e instanceof SocketTimeoutException) {
            return "tcp_timeout";
        }
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (message.contains("refused")) {
            return "refused";
        }
        if (message.contains("unreachable")) {
            return "unreachable";
        }
        if (message.contains("reset")) {
            return "reset";
        }
        return "connect_error";
    }

    private void realClientAttempts(Target target, Profile profile) {
        for (int i = 1; i <= ATTEMPTS && !cancelled; i++) {
            long at = elapsed();
            PathTestNativeResult r;
            try {
                r = PathTestNativeResult.parse(PathTestNative.native_attempt(profile.kind, target.address, target.port,
                        target.sni, profile.id, TLS_TIMEOUT_MS, AFTER_TLS_MS));
            } catch (Throwable e) {
                FileLog.e(e);
                r = PathTestNativeResult.parse(null);
            }
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, profile.name,
                    PathTestAttempt.STEP_REAL_CLIENT, i, ATTEMPTS, r.cls, r.ttfbMs, r.tcpMs, r.app, r.detail));
            step(1);
            if (i < ATTEMPTS) {
                sleep(INTERVAL_MS);
            }
        }
        if (cancelled) {
            step(ATTEMPTS);  // keeps the percentage honest after a cancel; the report says "cancelled"
        }
    }

    /** The platform TLS stack (Conscrypt) to the same host: a second opinion that is not our fingerprint. */
    private void platformTlsAttempts(Target target) {
        for (int i = 1; i <= ATTEMPTS && !cancelled; i++) {
            long at = elapsed();
            long begin = System.nanoTime();
            String result;
            String detail = "";
            boolean connected = false;
            try (Socket plain = new Socket()) {
                plain.connect(new InetSocketAddress(target.address, target.port), 5000);
                connected = true;
                plain.setSoTimeout(TLS_TIMEOUT_MS);
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                try (SSLSocket tls = (SSLSocket) factory.createSocket(plain, target.sni, target.port, false)) {
                    SSLParameters parameters = tls.getSSLParameters();
                    parameters.setServerNames(java.util.Collections.singletonList(new SNIHostName(target.sni)));
                    tls.setSSLParameters(parameters);
                    tls.startHandshake();
                    result = PathTestAttempt.OK;
                }
            } catch (SocketTimeoutException e) {
                // A timeout before TCP connected is not silence from the server.
                result = connected ? PathTestAttempt.SILENT : PathTestAttempt.CONNECT_FAILED;
                detail = connected ? "no_answer" : "tcp_timeout";
            } catch (javax.net.ssl.SSLHandshakeException e) {
                // The server answered with a certificate we do not accept: it is there, TLS reached it.
                String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
                if (m.contains("certificate") || m.contains("trust") || m.contains("hostname")) {
                    result = PathTestAttempt.OK;
                    detail = "certificate_not_accepted";
                } else if (m.contains("reset")) {
                    result = PathTestAttempt.RST;
                } else if (m.contains("closed") || m.contains("eof") || m.contains("end of stream")) {
                    result = PathTestAttempt.FIN;
                } else {
                    result = PathTestAttempt.ALERT;
                }
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
                if (m.contains("reset")) {
                    result = PathTestAttempt.RST;
                } else if (m.contains("closed") || m.contains("eof") || m.contains("end of stream")) {
                    result = PathTestAttempt.FIN;
                } else {
                    result = PathTestAttempt.CONNECT_FAILED;
                    detail = connectDetail(e);
                }
            }
            long ms = (System.nanoTime() - begin) / 1000000;
            report.add(new PathTestAttempt(at, target.reportHost.id, target.role, target.kind, "conscrypt",
                    PathTestAttempt.STEP_PLATFORM_TLS, i, ATTEMPTS, result, PathTestAttempt.OK.equals(result) ? ms : -1,
                    -1, "", detail));
            step(1);
            if (i < ATTEMPTS) {
                sleep(INTERVAL_MS);
            }
        }
        if (cancelled) {
            step(ATTEMPTS);
        }
    }

    // ------------------------------------------------------------------------------------------ environment

    private static String isoTime(long millis) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
        return format.format(new Date(millis));
    }

    private Map<String, String> collectEnvironment() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("app", "zastogram_android");
        env.put("app_version", String.valueOf(BuildVars.BUILD_VERSION_STRING));
        env.put("package", String.valueOf(ApplicationLoader.getApplicationId()));
        env.put("debug_build", String.valueOf(BuildVars.DEBUG_VERSION));
        env.put("time_local", isoTime(startedAt));
        TimeZone zone = TimeZone.getDefault();
        env.put("timezone", zone.getID());
        env.put("timezone_offset_min", String.valueOf(zone.getOffset(startedAt) / 60000));
        env.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        env.put("android_sdk", String.valueOf(Build.VERSION.SDK_INT));
        env.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown");
        Context context = ApplicationLoader.applicationContext;
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network active = cm.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
            String type = "none";
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    type = "wifi";
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    type = "cellular";
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    type = "ethernet";
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    type = "vpn";
                } else {
                    type = "other";
                }
                env.put("vpn_active", String.valueOf(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)));
                env.put("network_metered", String.valueOf(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)));
                env.put("network_validated", String.valueOf(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)));
            }
            env.put("network_type", type);
        } catch (Throwable e) {
            env.put("network_type", "unknown");
        }
        try {
            TelephonyManager telephony = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
            String operator = telephony == null ? "" : telephony.getNetworkOperatorName();
            env.put("mobile_operator", operator == null || operator.isEmpty() ? "none" : operator);
        } catch (Throwable ignore) {
        }
        try {
            env.put("private_dns_mode", String.valueOf(Settings.Global.getString(context.getContentResolver(), "private_dns_mode")));
        } catch (Throwable ignore) {
        }
        env.put("proxy_entries", String.valueOf(SharedConfig.proxyList.size()));
        env.put("proxy_in_use", String.valueOf(SharedConfig.isProxyEnabled()));
        env.put("probe_scope", allServers ? "all_servers" : "selected_only");
        env.put("probe_gate", "one_host_at_a_time_pause_10_20s_controls_ride_with_first");
        env.put("wss_transport_enabled", String.valueOf(SharedConfig.wssTransportEnabled));
        env.put("attempts_per_probe", String.valueOf(ATTEMPTS));
        env.put("interval_ms", String.valueOf(INTERVAL_MS));
        env.put("tls_timeout_ms", String.valueOf(TLS_TIMEOUT_MS));
        env.put("dns_resolver", "platform_getaddrinfo");
        env.put("probe_code", "real_client_sockets_and_hello_composer");
        env.put("faketls_fragmentation", "none_in_probe");
        try {
            env.put("faketls_profiles", PathTestNative.native_fakeTlsProfiles().replace(';', ' '));
        } catch (Throwable ignore) {
        }
        return env;
    }

    private static void write(File file, String content) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
