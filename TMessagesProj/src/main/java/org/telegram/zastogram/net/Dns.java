package org.telegram.zastogram.net;

import android.annotation.SuppressLint;
import android.net.DnsResolver;
import android.os.AsyncTask;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ProxyRuntimeStateStore;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLException;

/** Host names of proxies and relays: a cache, the system resolver, then DNS over HTTPS; and the config of Telegram from TXT records. */
public final class Dns {

    private Dns() {
    }

    /** Telegram's own code stays in ConnectionsManager untouched and unused. */
    private static final ThreadPoolExecutor RESOLVER = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(128), new ThreadFactory() {
        private final AtomicInteger count = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable r) {
            return new Thread(r, "DnsAsyncTask #" + count.getAndIncrement());
        }
    });
    static {
        RESOLVER.allowCoreThreadTimeOut(true);
    }

    public static final boolean ENABLED = true;

    private static final String DOH_USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36";
    private static final String DOH_GOOGLE_QUERY_ENDPOINT = "https://dns.google/resolve";
    private static final String DOH_CLOUDFLARE_QUERY_ENDPOINT = "https://cloudflare-dns.com/dns-query";
    private static final int HOST_RESOLVER_SYSTEM_TIMEOUT_MS = 1500;
    private static final int HOST_RESOLVER_DOH_CONNECT_TIMEOUT_MS = 1000;
    private static final int HOST_RESOLVER_DOH_READ_TIMEOUT_MS = 1500;
    private static final int HOST_RESOLVER_TOTAL_TIMEOUT_MS = 3000;
    private static final long HOST_RESOLVER_MAX_FRESH_TTL_MS = 30 * 60 * 1000L;
    private static final long HOST_RESOLVER_STALE_TTL_MS = 24 * 60 * 60 * 1000L;
    private static final long HOST_RESOLVER_NEGATIVE_TTL_MS = 45 * 1000L;
    private static final String DNS_NEGATIVE_CACHE_NATIVE_SENTINEL = "dns_negative_cache_hit";
    private static final String DNS_BLOCKED_ZERO_NATIVE_SENTINEL = "dns_blocked_zero_address";
    private static final String DNS_REASON_ALL_RESOLVERS_FAILED = "all_resolvers_failed";
    private static final String DNS_REASON_NO_IPV4_ANSWER = "no_ipv4_answer";
    private static final String DNS_REASON_NXDOMAIN = "nxdomain";
    private static final String DNS_REASON_TIMEOUT = "timeout";

    private static AsyncTask currentTask;
    private static long lastDnsRequestTime;
    private static final HashMap<String, ResolveHostByNameTask> resolvingHostnameTasks = new HashMap<>();
    private static final AtomicInteger dnsResolveGeneration = new AtomicInteger(1);
    private static final Executor DNS_DIRECT_EXECUTOR = Runnable::run;

    // Насколько быстрый повторный запрос имени считать признаком того, что
    // выданный адрес не сработал.
    private static final long ADDRESS_RETRY_WINDOW_MS = 20_000L;

    private static class ResolvedDomain {

        public final List<String> ipv4;
        public final List<String> ipv6;
        private int preferredIndex;
        private long lastHandOutTime;
        final long expiresAtMs;
        final long staleExpiresAtMs;
        final String source;

        public ResolvedDomain(List<String> ipv4Addresses, List<String> ipv6Addresses, long expiresAtMs, long staleExpiresAtMs, String source) {
            ipv4 = ipv4Addresses != null ? ipv4Addresses : new ArrayList<>();
            ipv6 = ipv6Addresses != null ? ipv6Addresses : new ArrayList<>();
            this.expiresAtMs = expiresAtMs;
            this.staleExpiresAtMs = staleExpiresAtMs;
            this.source = source;
        }

        public boolean isFresh(long now) {
            return now <= expiresAtMs && hasAddresses();
        }

        public boolean isStale(long now) {
            return now <= staleExpiresAtMs && hasAddresses();
        }

        public boolean hasAddresses() {
            return !ipv4.isEmpty() || !ipv6.isEmpty();
        }

        public String getAddress() {
            // IPv6 первым, когда он есть: у веб-релеев Telegram IPv4-адрес
            // обычно единственный и режется целиком, а IPv6 их сразу два и
            // блокируют их заметно реже. Если IPv6 у устройства нет, резолвер
            // его и не вернёт, и остаётся прежнее поведение.
            // Порядок семейств выбирается по тому, что у устройства реально
            // есть. При отключённом IPv4 начинать с него — значит тратить
            // попытку впустую на каждом соединении: диалоги и медиа грузятся
            // ощутимо дольше. При работающем IPv4 он идёт первым, потому что
            // глобальный IPv6-адрес ещё не означает маршрут до релея.
            List<String> addresses;
            if (!ipv6.isEmpty() && !deviceHasGlobalIpv4()) {
                addresses = new ArrayList<>(ipv6);
                addresses.addAll(ipv4);
            } else {
                addresses = new ArrayList<>(ipv4);
                addresses.addAll(ipv6);
            }
            if (addresses.isEmpty()) {
                addresses = ipv4.isEmpty() ? ipv6 : ipv4;
            }
            // Держимся адреса, который работает, и уходим с него только при
            // отказе. Признак отказа — повторный запрос того же имени вскоре
            // после предыдущего: успешное соединение живёт минутами и заново
            // резолвить имя не заставляет, а неудачная попытка возвращается
            // сюда почти сразу.
            long now = SystemClock.elapsedRealtime();
            if (lastHandOutTime != 0 && now - lastHandOutTime < ADDRESS_RETRY_WINDOW_MS) {
                preferredIndex++;
            }
            lastHandOutTime = now;
            int index = Math.abs(preferredIndex) % addresses.size();
            return addresses.get(index);
        }
    }

    private static class NegativeDnsCacheEntry {
        final long expiresAtMs;
        final String reason;

        NegativeDnsCacheEntry(long expiresAtMs, String reason) {
            this.expiresAtMs = expiresAtMs;
            this.reason = TextUtils.isEmpty(reason) ? DNS_REASON_ALL_RESOLVERS_FAILED : reason;
        }

        boolean isFresh(long now) {
            return now <= expiresAtMs;
        }
    }

    private static HashMap<String, ResolvedDomain> dnsCache = new HashMap<>();
    private static HashMap<String, NegativeDnsCacheEntry> negativeDnsCache = new HashMap<>();

    public static void onRequestNewServerIpAndPort(final int second, final int currentAccount) {
        Utilities.globalQueue.postRunnable(() -> {
            boolean networkOnline = ApplicationLoader.isNetworkOnline();
            Utilities.stageQueue.postRunnable(() -> {
                FileLog.d("13. currentTask == " + currentTask);
                if (currentTask != null || second == 0 && Math.abs(lastDnsRequestTime - System.currentTimeMillis()) < 10000 || !networkOnline) {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("don't start task, current task = " + currentTask + " next task = " + second + " time diff = " + Math.abs(lastDnsRequestTime - System.currentTimeMillis()) + " network = " + ApplicationLoader.isNetworkOnline());
                    }
                    return;
                }
                lastDnsRequestTime = System.currentTimeMillis();
                if (second == 2) {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("start cloudflare txt task");
                    }
                    CloudflareDnsLoadTask task = new CloudflareDnsLoadTask(currentAccount);
                    task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, null, null, null);
                    FileLog.d("9. currentTask = cloudflare");
                    currentTask = task;
                } else {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("start google txt task");
                    }
                    GoogleDnsLoadTask task = new GoogleDnsLoadTask(currentAccount);
                    task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, null, null, null);
                    FileLog.d("11. currentTask = dnstxt");
                    currentTask = task;
                }
            });
        });
    }

    private static String normalizeDnsCacheHost(String hostName) {
        if (TextUtils.isEmpty(hostName)) {
            return "";
        }
        return hostName.trim().toLowerCase(Locale.US);
    }

    private static NegativeDnsCacheEntry readNegativeDnsCache(String hostName, long now) {
        String key = normalizeDnsCacheHost(hostName);
        if (key.length() == 0) {
            return null;
        }
        synchronized (negativeDnsCache) {
            NegativeDnsCacheEntry entry = negativeDnsCache.get(key);
            if (entry == null) {
                return null;
            }
            if (entry.isFresh(now)) {
                return entry;
            }
            negativeDnsCache.remove(key);
            return null;
        }
    }

    private static void recordNegativeDnsCache(String hostName, String reason) {
        String key = normalizeDnsCacheHost(hostName);
        if (key.length() == 0) {
            return;
        }
        String safeReason = TextUtils.isEmpty(reason) ? DNS_REASON_ALL_RESOLVERS_FAILED : reason;
        long now = SystemClock.elapsedRealtime();
        synchronized (negativeDnsCache) {
            negativeDnsCache.put(key, new NegativeDnsCacheEntry(now + HOST_RESOLVER_NEGATIVE_TTL_MS, safeReason));
        }
        FileLog.d("dns_resolver negative_cache_store host=" + key + " reason=" + safeReason + " ttl_ms=" + HOST_RESOLVER_NEGATIVE_TTL_MS);
    }

    private static void clearNegativeDnsCache(String hostName) {
        String key = normalizeDnsCacheHost(hostName);
        if (key.length() == 0) {
            return;
        }
        synchronized (negativeDnsCache) {
            negativeDnsCache.remove(key);
        }
    }

    private static void logNegativeDnsCacheHit(String hostName, NegativeDnsCacheEntry entry, long now) {
        String key = normalizeDnsCacheHost(hostName);
        long ttl = Math.max(0, entry.expiresAtMs - now);
        FileLog.d("dns_resolver negative_cache_hit host=" + key + " reason=" + entry.reason + " ttl_ms=" + ttl);
        ProxyRuntimeStateStore.recordDnsNegativeCacheHit(hostName, entry.reason);
    }

    public static boolean isHostResolveNegativeCached(String hostName) {
        long now = SystemClock.elapsedRealtime();
        NegativeDnsCacheEntry entry = readNegativeDnsCache(hostName, now);
        if (entry == null) {
            return false;
        }
        logNegativeDnsCacheHit(hostName, entry, now);
        return true;
    }

    public static void getHostByName(String hostName, long address) {
        AndroidUtilities.runOnUIThread(() -> {
            long now = SystemClock.elapsedRealtime();
            ResolvedDomain resolvedDomain;
            synchronized (dnsCache) {
                resolvedDomain = dnsCache.get(hostName);
            }
            if (resolvedDomain != null && resolvedDomain.isFresh(now)) {
                String cachedAddress = resolvedDomain.getAddress();
                if (isBlockedZeroAddress(cachedAddress)) {
                    synchronized (dnsCache) {
                        dnsCache.remove(hostName);
                    }
                    ConnectionsManager.native_onHostNameResolved(hostName, address, DNS_BLOCKED_ZERO_NATIVE_SENTINEL);
                    return;
                }
                clearNegativeDnsCache(hostName);
                logDnsResult("cache", "success", hostName, resolvedDomain);
                ProxyRuntimeStateStore.recordDnsResolveSuccess(hostName, "cache");
                ConnectionsManager.native_onHostNameResolved(hostName, address, cachedAddress);
            } else {
                NegativeDnsCacheEntry negativeEntry = readNegativeDnsCache(hostName, now);
                if (negativeEntry != null) {
                    logNegativeDnsCacheHit(hostName, negativeEntry, now);
                    ConnectionsManager.native_onHostNameResolved(hostName, address, DNS_NEGATIVE_CACHE_NATIVE_SENTINEL);
                    return;
                }
                ResolveHostByNameTask task = resolvingHostnameTasks.get(hostName);
                if (task == null) {
                    task = new ResolveHostByNameTask(hostName);
                    task.addAddress(address);
                    resolvingHostnameTasks.put(hostName, task);
                    try {
                        task.executeOnExecutor(RESOLVER, null, null, null);
                    } catch (Throwable e) {
                        resolvingHostnameTasks.remove(hostName);
                        FileLog.e(e);
                        ConnectionsManager.native_onHostNameResolved(hostName, address, "");
                        return;
                    }
                } else {
                    task.addAddress(address);
                }
            }
        });
    }

    private static DohJsonResponse loadDohJson(String endpoint, String name, String type, String extraQuery, int connectTimeout, int readTimeout, AsyncTask<?, ?, ?> task) throws Exception {
        if (TextUtils.isEmpty(name)) {
            throw new UnknownHostException("empty_host");
        }
        StringBuilder urlBuilder = new StringBuilder(endpoint);
        urlBuilder.append("?name=").append(URLEncoder.encode(name, "UTF-8")).append("&type=").append(URLEncoder.encode(type, "UTF-8"));
        if (!TextUtils.isEmpty(extraQuery)) {
            urlBuilder.append("&").append(extraQuery);
        }
        URLConnection httpConnection = new URL(urlBuilder.toString()).openConnection();
        httpConnection.addRequestProperty("User-Agent", DOH_USER_AGENT);
        httpConnection.addRequestProperty("Accept", "application/dns-json");
        httpConnection.setConnectTimeout(connectTimeout);
        httpConnection.setReadTimeout(readTimeout);
        httpConnection.connect();

        ByteArrayOutputStream outbuf = new ByteArrayOutputStream();
        InputStream httpConnectionStream = null;
        try {
            httpConnectionStream = httpConnection.getInputStream();
            byte[] data = new byte[1024 * 32];
            while (true) {
                if (task != null && task.isCancelled()) {
                    break;
                }
                int read = httpConnectionStream.read(data);
                if (read > 0) {
                    outbuf.write(data, 0, read);
                } else if (read == -1) {
                    break;
                } else {
                    break;
                }
            }
            return new DohJsonResponse(outbuf.toByteArray(), (int) (httpConnection.getDate() / 1000));
        } finally {
            try {
                if (httpConnectionStream != null) {
                    httpConnectionStream.close();
                }
            } catch (Throwable e) {
                FileLog.e(e, false);
            }
            try {
                outbuf.close();
            } catch (Exception ignore) {

            }
        }
    }

    private static String dohQueryParam(String name, String value) throws Exception {
        return URLEncoder.encode(name, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8");
    }

    private static void logDohExpectedFailure(String source, String host, String endpoint, Throwable e) {
        FileLog.d("dns_resolver fallback provider=" + source + " host=" + host + " reason=" + e.getClass().getSimpleName() + " endpoint=" + endpoint);
    }

    private static void logHostResolverExpectedFailure(String provider, String host, String reason) {
        FileLog.d("dns_resolver fallback provider=" + provider + " host=" + host + " reason=" + reason);
    }

    private static void logDnsResult(String provider, String result, String host, ResolvedDomain resolvedDomain) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        int ipv4Count = resolvedDomain == null ? 0 : resolvedDomain.ipv4.size();
        int ipv6Count = resolvedDomain == null ? 0 : resolvedDomain.ipv6.size();
        String source = resolvedDomain == null ? "" : resolvedDomain.source;
        FileLog.d("dns_resolver provider=" + provider + " result=" + result + " host=" + host + " ipv4=" + ipv4Count + " ipv6=" + ipv6Count + " source=" + source);
    }

    private static boolean isBlockedZeroAddress(String address) {
        if (TextUtils.isEmpty(address)) {
            return false;
        }
        String normalized = address.trim();
        int zoneIndex = normalized.indexOf('%');
        if (zoneIndex >= 0) {
            normalized = normalized.substring(0, zoneIndex);
        }
        if ("0.0.0.0".equals(normalized)
                || "::".equals(normalized)
                || "0:0:0:0:0:0:0:0".equals(normalized)) {
            return true;
        }
        try {
            return InetAddress.getByName(normalized).isAnyLocalAddress();
        } catch (Exception ignore) {
            return false;
        }
    }

    private static ArrayList<String> filterBlockedZeroIpv4Addresses(List<String> rawAddresses, ResolveContext context) {
        ArrayList<String> addresses = new ArrayList<>();
        if (rawAddresses == null) {
            return addresses;
        }
        for (int a = 0, N = rawAddresses.size(); a < N; a++) {
            String address = rawAddresses.get(a);
            if (TextUtils.isEmpty(address)) {
                continue;
            }
            if (isBlockedZeroAddress(address)) {
                if (context != null) {
                    context.recordBlockedZeroAddress();
                }
                continue;
            }
            if (!addresses.contains(address)) {
                addresses.add(address);
            }
        }
        return addresses;
    }

    private static ArrayList<String> filterBlockedZeroIpv6Addresses(List<String> rawAddresses, ResolveContext context) {
        ArrayList<String> addresses = new ArrayList<>();
        if (rawAddresses == null) {
            return addresses;
        }
        for (int a = 0, N = rawAddresses.size(); a < N; a++) {
            String address = rawAddresses.get(a);
            if (TextUtils.isEmpty(address)) {
                continue;
            }
            if (isBlockedZeroAddress(address)) {
                if (context != null) {
                    context.recordBlockedZeroAddress();
                }
                continue;
            }
            if (!addresses.contains(address)) {
                addresses.add(address);
            }
        }
        return addresses;
    }

    private static ArrayList<String> filterIpv4Addresses(List<InetAddress> inetAddresses, ResolveContext context) {
        ArrayList<String> addresses = new ArrayList<>();
        if (inetAddresses == null) {
            return addresses;
        }
        for (int a = 0, N = inetAddresses.size(); a < N; a++) {
            InetAddress inetAddress = inetAddresses.get(a);
            if (inetAddress instanceof Inet4Address) {
                String hostAddress = inetAddress.getHostAddress();
                if (isBlockedZeroAddress(hostAddress)) {
                    if (context != null) {
                        context.recordBlockedZeroAddress();
                    }
                    continue;
                }
                if (!TextUtils.isEmpty(hostAddress) && !addresses.contains(hostAddress)) {
                    addresses.add(hostAddress);
                }
            }
        }
        return addresses;
    }

    private static ArrayList<String> filterIpv6Addresses(List<InetAddress> inetAddresses, ResolveContext context) {
        ArrayList<String> addresses = new ArrayList<>();
        if (inetAddresses == null) {
            return addresses;
        }
        for (int a = 0, N = inetAddresses.size(); a < N; a++) {
            InetAddress inetAddress = inetAddresses.get(a);
            if (inetAddress instanceof Inet6Address) {
                String hostAddress = inetAddress.getHostAddress();
                if (isBlockedZeroAddress(hostAddress)) {
                    if (context != null) {
                        context.recordBlockedZeroAddress();
                    }
                    continue;
                }
                if (!TextUtils.isEmpty(hostAddress) && !addresses.contains(hostAddress)) {
                    addresses.add(hostAddress);
                }
            }
        }
        return addresses;
    }

    private static ResolvedDomain resolvedDomainFromIpv4Addresses(ArrayList<String> addresses, String source) {
        return resolvedDomainFromAddresses(addresses, new ArrayList<>(), source, HOST_RESOLVER_MAX_FRESH_TTL_MS);
    }

    private static ResolvedDomain resolvedDomainFromAddresses(List<String> ipv4, List<String> ipv6, String source, long ttlMs) {
        ArrayList<String> filteredIpv4 = filterBlockedZeroIpv4Addresses(ipv4, null);
        ArrayList<String> filteredIpv6 = filterBlockedZeroIpv6Addresses(ipv6, null);
        if (filteredIpv4.isEmpty() && filteredIpv6.isEmpty()) {
            return null;
        }
        long now = SystemClock.elapsedRealtime();
        long freshTtl = Math.max(1, Math.min(ttlMs, HOST_RESOLVER_MAX_FRESH_TTL_MS));
        return new ResolvedDomain(filteredIpv4, filteredIpv6, now + freshTtl, now + freshTtl + HOST_RESOLVER_STALE_TTL_MS, source);
    }

    @SuppressLint("NewApi")
    private static ArrayList<String> queryAndroidDnsResolverAaaa(ResolveContext context) {
        ArrayList<String> empty = new ArrayList<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return empty;
        }
        // Без собственного IPv6 у устройства AAAA-адрес недостижим, и выдать
        // его значило бы заменить рабочий путь на заведомо мёртвый.
        if (!deviceHasGlobalIpv6()) {
            return empty;
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ArrayList<String>> result = new AtomicReference<>();
        CancellationSignal cancellationSignal = new CancellationSignal();
        try {
            DnsResolver.getInstance().query(null, context.host, DnsResolver.TYPE_AAAA, DnsResolver.FLAG_EMPTY, DNS_DIRECT_EXECUTOR, cancellationSignal, new DnsResolver.Callback<List<InetAddress>>() {
                @Override
                public void onAnswer(List<InetAddress> answer, int rcode) {
                    result.set(filterIpv6Addresses(answer, context));
                    latch.countDown();
                }

                @Override
                public void onError(DnsResolver.DnsException e) {
                    latch.countDown();
                }
            });
            if (!latch.await(HOST_RESOLVER_SYSTEM_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                cancellationSignal.cancel();
                logHostResolverExpectedFailure("system", context.host, "android_aaaa_timeout");
                return empty;
            }
        } catch (InterruptedException e) {
            cancellationSignal.cancel();
            Thread.currentThread().interrupt();
            return empty;
        } catch (Throwable e) {
            cancellationSignal.cancel();
            return empty;
        }
        ArrayList<String> addresses = result.get();
        return addresses != null ? addresses : empty;
    }

    private static boolean deviceHasGlobalIpv4() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                    InetAddress inetAddress = interfaceAddress.getAddress();
                    if (!(inetAddress instanceof Inet4Address)) {
                        continue;
                    }
                    if (inetAddress.isLinkLocalAddress() || inetAddress.isLoopbackAddress()
                            || inetAddress.isMulticastAddress()) {
                        continue;
                    }
                    return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    private static boolean deviceHasGlobalIpv6() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                    InetAddress inetAddress = interfaceAddress.getAddress();
                    if (!(inetAddress instanceof Inet6Address)) {
                        continue;
                    }
                    if (inetAddress.isLinkLocalAddress() || inetAddress.isLoopbackAddress()
                            || inetAddress.isMulticastAddress() || inetAddress.isSiteLocalAddress()) {
                        continue;
                    }
                    return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    @SuppressLint("NewApi")
    private static ResolvedDomain tryAndroidDnsResolverA(ResolveContext context) {
        String hostName = context.host;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null;
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ArrayList<String>> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CancellationSignal cancellationSignal = new CancellationSignal();
        try {
            DnsResolver.getInstance().query(null, hostName, DnsResolver.TYPE_A, DnsResolver.FLAG_EMPTY, DNS_DIRECT_EXECUTOR, cancellationSignal, new DnsResolver.Callback<List<InetAddress>>() {
                @Override
                public void onAnswer(List<InetAddress> answer, int rcode) {
                    result.set(filterIpv4Addresses(answer, context));
                    latch.countDown();
                }

                @Override
                public void onError(DnsResolver.DnsException e) {
                    error.set(e);
                    latch.countDown();
                }
            });
            if (!latch.await(HOST_RESOLVER_SYSTEM_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                cancellationSignal.cancel();
                logHostResolverExpectedFailure("system", hostName, "android_timeout");
                return null;
            }
        } catch (InterruptedException e) {
            cancellationSignal.cancel();
            Thread.currentThread().interrupt();
            logHostResolverExpectedFailure("system", hostName, "android_" + e.getClass().getSimpleName());
            return null;
        } catch (Throwable e) {
            cancellationSignal.cancel();
            logHostResolverExpectedFailure("system", hostName, "android_" + e.getClass().getSimpleName());
            return null;
        }
        Throwable resolverError = error.get();
        if (resolverError != null) {
            logHostResolverExpectedFailure("system", hostName, "android_" + resolverError.getClass().getSimpleName());
            return null;
        }
        // AAAA спрашиваем отдельным запросом: без него список IPv6 всегда пуст,
        // и клиент не может воспользоваться шестым протоколом, даже когда он
        // есть у устройства. У веб-релеев Telegram единичные IPv4-адреса,
        // которые режутся целиком, поэтому IPv6-путь часто оказывается
        // единственным рабочим.
        ArrayList<String> ipv6Addresses = queryAndroidDnsResolverAaaa(context);
        ResolvedDomain resolvedDomain = resolvedDomainFromAddresses(
                result.get(), ipv6Addresses, "system", HOST_RESOLVER_MAX_FRESH_TTL_MS);
        if (resolvedDomain == null) {
            logHostResolverExpectedFailure("system", hostName, "android_no_ipv4_answer");
        }
        return resolvedDomain;
    }

    private static ResolvedDomain tryInetAddressA(ResolveContext context) {
        String hostName = context.host;
        try {
            InetAddress[] inetAddresses = InetAddress.getAllByName(hostName);
            ArrayList<String> addresses = new ArrayList<>(inetAddresses.length);
            ArrayList<String> ipv6Addresses = new ArrayList<>(inetAddresses.length);
            for (int a = 0; a < inetAddresses.length; a++) {
                InetAddress inetAddress = inetAddresses[a];
                if (inetAddress instanceof Inet4Address) {
                    String hostAddress = inetAddress.getHostAddress();
                    if (isBlockedZeroAddress(hostAddress)) {
                        context.recordBlockedZeroAddress();
                        continue;
                    }
                    if (!TextUtils.isEmpty(hostAddress) && !addresses.contains(hostAddress)) {
                        addresses.add(hostAddress);
                    }
                } else if (inetAddress instanceof Inet6Address) {
                    String hostAddress = inetAddress.getHostAddress();
                    if (isBlockedZeroAddress(hostAddress)) {
                        context.recordBlockedZeroAddress();
                        continue;
                    }
                    if (!TextUtils.isEmpty(hostAddress) && !ipv6Addresses.contains(hostAddress)) {
                        ipv6Addresses.add(hostAddress);
                    }
                }
            }
            ResolvedDomain resolvedDomain = resolvedDomainFromAddresses(addresses, ipv6Addresses, "system", HOST_RESOLVER_MAX_FRESH_TTL_MS);
            if (resolvedDomain == null) {
                logHostResolverExpectedFailure("system", hostName, "inet_no_answer");
            }
            return resolvedDomain;
        } catch (UnknownHostException e) {
            logHostResolverExpectedFailure("system", hostName, "inet_" + e.getClass().getSimpleName());
        } catch (Exception e) {
            FileLog.e(e, false);
        }
        return null;
    }

    private static ResolvedDomain parseDohHostResponse(byte[] bytes, String source, ResolveContext context) throws Exception {
        JSONObject jsonObject = new JSONObject(new String(bytes));
        JSONArray array = jsonObject.optJSONArray("Answer");
        if (array == null) {
            return null;
        }
        ArrayList<String> ipv4 = new ArrayList<>();
        ArrayList<String> ipv6 = new ArrayList<>();
        long ttlMs = HOST_RESOLVER_MAX_FRESH_TTL_MS;
        for (int a = 0; a < array.length(); a++) {
            JSONObject object = array.getJSONObject(a);
            int type = object.optInt("type");
            String data = object.optString("data");
            if (TextUtils.isEmpty(data)) {
                continue;
            }
            long answerTtl = Math.max(1, object.optLong("TTL", 300)) * 1000L;
            ttlMs = Math.min(ttlMs, answerTtl);
            if (type == 1 && data.indexOf('.') > 0 && !ipv4.contains(data)) {
                if (isBlockedZeroAddress(data)) {
                    if (context != null) {
                        context.recordBlockedZeroAddress();
                    }
                    continue;
                }
                ipv4.add(data);
            } else if (type == 28 && data.indexOf(':') > 0 && !ipv6.contains(data)) {
                if (isBlockedZeroAddress(data)) {
                    if (context != null) {
                        context.recordBlockedZeroAddress();
                    }
                    continue;
                }
                ipv6.add(data);
            }
        }
        return resolvedDomainFromAddresses(ipv4, ipv6, source, ttlMs);
    }

    private static int remainingDnsBudgetMs(ResolveContext context, int requestedMs) {
        long elapsed = SystemClock.elapsedRealtime() - context.startedAtMs;
        long remaining = Math.max(1, context.timeoutMs - elapsed);
        return (int) Math.max(1, Math.min(requestedMs, remaining));
    }

    private static boolean dnsBudgetExpired(ResolveContext context) {
        return SystemClock.elapsedRealtime() - context.startedAtMs >= context.timeoutMs;
    }

    private static ResolvedDomain resolveDohAddress(ResolveContext context, String provider, String endpoint, int type, String extraQuery) throws Exception {
        if (dnsBudgetExpired(context)) {
            return null;
        }
        String typeName = type == 28 ? "AAAA" : "A";
        DohJsonResponse response = loadDohJson(
                endpoint,
                context.host,
                typeName,
                extraQuery,
                remainingDnsBudgetMs(context, HOST_RESOLVER_DOH_CONNECT_TIMEOUT_MS),
                remainingDnsBudgetMs(context, HOST_RESOLVER_DOH_READ_TIMEOUT_MS),
                null
        );
        return parseDohHostResponse(response.bytes, provider, context);
    }

    private static ResolvedDomain resolveFromDnsCache(String host, boolean freshOnly) {
        ResolvedDomain cached;
        synchronized (dnsCache) {
            cached = dnsCache.get(host);
        }
        if (cached == null) {
            return null;
        }
        long now = SystemClock.elapsedRealtime();
        if (cached.isFresh(now) || (!freshOnly && cached.isStale(now))) {
            return cached;
        }
        return null;
    }

    private static ResolvedDomain resolveHost(String host, int type, ResolveContext context, AsyncTask<?, ?, ?> task) {
        if (TextUtils.isEmpty(host)) {
            logDnsResult("chain", "invalid_host", host, null);
            return null;
        }
        ResolvedDomain stale = resolveFromDnsCache(host, false);
        boolean systemFailed = false;
        boolean googleFailed = false;
        boolean cloudflareFailed = false;
        for (HostResolver resolver : HOST_RESOLVER_CHAIN) {
            if ((task != null && task.isCancelled()) || dnsBudgetExpired(context)) {
                if (dnsBudgetExpired(context)) {
                    context.recordFailureReason(DNS_REASON_TIMEOUT);
                }
                break;
            }
            String resolverName = resolver.name();
            try {
                ResolvedDomain resolved = resolver.resolve(host, type, context);
                if (resolved != null && resolved.hasAddresses()) {
                    clearNegativeDnsCache(host);
                    logDnsResult(resolver.name(), "success", host, resolved);
                    ProxyRuntimeStateStore.recordDnsResolveSuccess(host, resolver.name());
                    return resolved;
                }
                context.recordFailureReason(DNS_REASON_NO_IPV4_ANSWER);
                if (isDnsOutageProvider(resolverName)) {
                    if ("system".equals(resolverName)) {
                        systemFailed = true;
                    } else if ("google_json_doh".equals(resolverName)) {
                        googleFailed = true;
                    } else if ("cloudflare_json_doh".equals(resolverName)) {
                        cloudflareFailed = true;
                    }
                    ProxyRuntimeStateStore.recordDnsResolverProviderFailure(host, resolver.name(), "empty");
                }
            } catch (FileNotFoundException | UnknownHostException | SocketTimeoutException | SSLException e) {
                context.recordFailureReason(dnsFailureReasonForException(e));
                if (isDnsOutageProvider(resolverName)) {
                    if ("system".equals(resolverName)) {
                        systemFailed = true;
                    } else if ("google_json_doh".equals(resolverName)) {
                        googleFailed = true;
                    } else if ("cloudflare_json_doh".equals(resolverName)) {
                        cloudflareFailed = true;
                    }
                    ProxyRuntimeStateStore.recordDnsResolverProviderFailure(host, resolver.name(), e.getClass().getSimpleName());
                }
                FileLog.d("dns_resolver fallback provider=" + resolver.name() + " host=" + host + " reason=" + e.getClass().getSimpleName());
            } catch (Throwable e) {
                FileLog.e(e, false);
            }
        }
        if (stale != null && stale.isStale(SystemClock.elapsedRealtime())) {
            clearNegativeDnsCache(host);
            logDnsResult("cache", "stale_dns_used", host, stale);
            ProxyRuntimeStateStore.recordDnsResolveSuccess(host, "cache_stale");
            return stale;
        }
        if (!context.blockedZeroAddress()) {
            recordNegativeDnsCache(host, context.negativeReason());
        }
        ProxyRuntimeStateStore.recordDnsResolveChainFailure(host, systemFailed, googleFailed, cloudflareFailed);
        logDnsResult("chain", "resolve_failed", host, null);
        return null;
    }

    private static String dnsFailureReasonForException(Throwable e) {
        if (e instanceof SocketTimeoutException) {
            return DNS_REASON_TIMEOUT;
        }
        if (e instanceof UnknownHostException || e instanceof FileNotFoundException) {
            return DNS_REASON_NXDOMAIN;
        }
        return DNS_REASON_ALL_RESOLVERS_FAILED;
    }

    private static boolean isDnsOutageProvider(String provider) {
        return "system".equals(provider)
                || "google_json_doh".equals(provider)
                || "cloudflare_json_doh".equals(provider);
    }

    private interface HostResolver {
        ResolvedDomain resolve(String host, int type, ResolveContext context) throws Exception;
        String name();
    }

    private static class ResolveContext {
        final String host;
        final boolean preferIpv6;
        final long startedAtMs;
        final int generation;
        final int timeoutMs;
        private String failureReason = DNS_REASON_ALL_RESOLVERS_FAILED;
        private boolean blockedZeroAddress;

        ResolveContext(String host, boolean preferIpv6, long startedAtMs, int generation, int timeoutMs) {
            this.host = host;
            this.preferIpv6 = preferIpv6;
            this.startedAtMs = startedAtMs;
            this.generation = generation;
            this.timeoutMs = timeoutMs;
        }

        void recordFailureReason(String reason) {
            if (TextUtils.isEmpty(reason)) {
                return;
            }
            if (DNS_REASON_TIMEOUT.equals(reason)
                    || DNS_REASON_ALL_RESOLVERS_FAILED.equals(failureReason)) {
                failureReason = reason;
            } else if (DNS_REASON_NXDOMAIN.equals(reason)
                    && DNS_REASON_NO_IPV4_ANSWER.equals(failureReason)) {
                failureReason = reason;
            }
        }

        void recordBlockedZeroAddress() {
            blockedZeroAddress = true;
            recordFailureReason(DNS_REASON_NO_IPV4_ANSWER);
        }

        boolean blockedZeroAddress() {
            return blockedZeroAddress;
        }

        String negativeReason() {
            if (dnsBudgetExpired(this)) {
                return DNS_REASON_TIMEOUT;
            }
            return TextUtils.isEmpty(failureReason) ? DNS_REASON_ALL_RESOLVERS_FAILED : failureReason;
        }
    }

    private static class DnsCacheResolver implements HostResolver {
        @Override
        public ResolvedDomain resolve(String host, int type, ResolveContext context) {
            return resolveFromDnsCache(host, true);
        }

        @Override
        public String name() {
            return "cache";
        }
    }

    private static class SystemDnsResolver implements HostResolver {
        @Override
        public ResolvedDomain resolve(String host, int type, ResolveContext context) {
            ResolvedDomain android = tryAndroidDnsResolverA(context);
            if (android != null) {
                return android;
            }
            return tryInetAddressA(context);
        }

        @Override
        public String name() {
            return "system";
        }
    }

    private static class GoogleJsonDohResolver implements HostResolver {
        @Override
        public ResolvedDomain resolve(String host, int type, ResolveContext context) throws Exception {
            return resolveDohAddress(context, name(), DOH_GOOGLE_QUERY_ENDPOINT, type, dohQueryParam("edns_client_subnet", "0.0.0.0/0"));
        }

        @Override
        public String name() {
            return "google_json_doh";
        }
    }

    private static class CloudflareJsonDohResolver implements HostResolver {
        @Override
        public ResolvedDomain resolve(String host, int type, ResolveContext context) throws Exception {
            return resolveDohAddress(context, name(), DOH_CLOUDFLARE_QUERY_ENDPOINT, type, "");
        }

        @Override
        public String name() {
            return "cloudflare_json_doh";
        }
    }

    private static final HostResolver[] HOST_RESOLVER_CHAIN = new HostResolver[] {
            new DnsCacheResolver(),
            new SystemDnsResolver(),
            new GoogleJsonDohResolver(),
            new CloudflareJsonDohResolver()
    };

    private static String randomDohPadding() {
        int len = Utilities.random.nextInt(116) + 13;
        final String characters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder padding = new StringBuilder(len);
        for (int a = 0; a < len; a++) {
            padding.append(characters.charAt(Utilities.random.nextInt(characters.length())));
        }
        return padding.toString();
    }

    private static String dnsConfigDomain(int currentAccount) {
        if (ConnectionsManager.native_isTestBackend(currentAccount) != 0) {
            return "tapv3.stel.com";
        }
        return AccountInstance.getInstance(currentAccount).getMessagesController().dcDomainName;
    }

    private static NativeByteBuffer parseDnsTxtConfig(byte[] bytes) throws Exception {
        JSONObject jsonObject = new JSONObject(new String(bytes));
        JSONArray array = jsonObject.getJSONArray("Answer");
        int len = array.length();
        ArrayList<String> arrayList = new ArrayList<>(len);
        for (int a = 0; a < len; a++) {
            JSONObject object = array.getJSONObject(a);
            int type = object.getInt("type");
            if (type != 16) {
                continue;
            }
            arrayList.add(object.getString("data"));
        }
        Collections.sort(arrayList, (o1, o2) -> {
            int l1 = o1.length();
            int l2 = o2.length();
            if (l1 > l2) {
                return -1;
            } else if (l1 < l2) {
                return 1;
            }
            return 0;
        });
        StringBuilder builder = new StringBuilder();
        for (int a = 0; a < arrayList.size(); a++) {
            builder.append(arrayList.get(a).replace("\"", ""));
        }
        byte[] decodedBytes = Base64.decode(builder.toString(), Base64.DEFAULT);
        NativeByteBuffer buffer = new NativeByteBuffer(decodedBytes.length);
        buffer.writeBytes(decodedBytes);
        return buffer;
    }

    private static class DohJsonResponse {
        final byte[] bytes;
        final int responseDate;

        DohJsonResponse(byte[] bytes, int responseDate) {
            this.bytes = bytes;
            this.responseDate = responseDate;
        }
    }

    private static class ResolveHostByNameTask extends AsyncTask<Void, Void, ResolvedDomain> {

        private ArrayList<Long> addresses = new ArrayList<>();
        private String currentHostName;
        private boolean blockedZeroAddress;

        public ResolveHostByNameTask(String hostName) {
            super();
            currentHostName = hostName;
        }

        public void addAddress(long address) {
            if (addresses.contains(address)) {
                return;
            }
            addresses.add(address);
        }

        protected ResolvedDomain doInBackground(Void... voids) {
            ResolveContext context = new ResolveContext(currentHostName, false, SystemClock.elapsedRealtime(), dnsResolveGeneration.getAndIncrement(), HOST_RESOLVER_TOTAL_TIMEOUT_MS);
            ResolvedDomain result = resolveHost(currentHostName, DnsResolver.TYPE_A, context, this);
            blockedZeroAddress = context.blockedZeroAddress();
            return result;
        }

        @Override
        protected void onPostExecute(final ResolvedDomain result) {
            if (result != null) {
                clearNegativeDnsCache(currentHostName);
                synchronized (dnsCache) {
                    dnsCache.put(currentHostName, result);
                }
                for (int a = 0, N = addresses.size(); a < N; a++) {
                    ConnectionsManager.native_onHostNameResolved(currentHostName, addresses.get(a), result.getAddress());
                }
            } else {
                for (int a = 0, N = addresses.size(); a < N; a++) {
                    ConnectionsManager.native_onHostNameResolved(currentHostName, addresses.get(a), blockedZeroAddress ? DNS_BLOCKED_ZERO_NATIVE_SENTINEL : "");
                }
            }
            resolvingHostnameTasks.remove(currentHostName);
        }
    }

    private static class GoogleDnsLoadTask extends AsyncTask<Void, Void, NativeByteBuffer> {

        private int currentAccount;
        private int responseDate;

        public GoogleDnsLoadTask(int instance) {
            super();
            currentAccount = instance;
        }

        protected NativeByteBuffer doInBackground(Void... voids) {
            String domain = "";
            try {
                domain = dnsConfigDomain(currentAccount);
                DohJsonResponse response = loadDohJson(DOH_GOOGLE_QUERY_ENDPOINT, domain, "ANY", dohQueryParam("random_padding", randomDohPadding()), 5000, 5000, this);
                responseDate = response.responseDate;
                return parseDnsTxtConfig(response.bytes);
            } catch (FileNotFoundException | UnknownHostException | SocketTimeoutException | SSLException e) {
                logDohExpectedFailure("google_txt", domain, DOH_GOOGLE_QUERY_ENDPOINT, e);
            } catch (Throwable e) {
                FileLog.e(e, false);
            }
            return null;
        }

        @Override
        protected void onPostExecute(final NativeByteBuffer result) {
            Utilities.stageQueue.postRunnable(() -> {
                FileLog.d("3. currentTask = null, result = " + result);
                currentTask = null;
                if (result != null) {
                    ConnectionsManager.applyDnsConfig(currentAccount, result, responseDate);
                } else {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("failed to get google result");
                        FileLog.d("start cloudflare task");
                    }
                    CloudflareDnsLoadTask task = new CloudflareDnsLoadTask(currentAccount);
                    task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, null, null, null);
                    FileLog.d("4. currentTask = cloudflare");
                    currentTask = task;
                }
            });
        }
    }

    private static class CloudflareDnsLoadTask extends AsyncTask<Void, Void, NativeByteBuffer> {

        private int currentAccount;
        private int responseDate;

        public CloudflareDnsLoadTask(int instance) {
            super();
            currentAccount = instance;
        }

        protected NativeByteBuffer doInBackground(Void... voids) {
            String domain = "";
            try {
                domain = dnsConfigDomain(currentAccount);
                DohJsonResponse response = loadDohJson(DOH_CLOUDFLARE_QUERY_ENDPOINT, domain, "TXT", dohQueryParam("random_padding", randomDohPadding()), 5000, 5000, this);
                responseDate = response.responseDate;
                return parseDnsTxtConfig(response.bytes);
            } catch (FileNotFoundException | UnknownHostException | SocketTimeoutException | SSLException e) {
                logDohExpectedFailure("cloudflare_txt", domain, DOH_CLOUDFLARE_QUERY_ENDPOINT, e);
            } catch (Throwable e) {
                FileLog.e(e, false);
            }
            return null;
        }

        @Override
        protected void onPostExecute(final NativeByteBuffer result) {
            Utilities.stageQueue.postRunnable(() -> {
                FileLog.d("5. currentTask = null");
                currentTask = null;
                if (result != null) {
                    ConnectionsManager.applyDnsConfig(currentAccount, result, responseDate);
                } else {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("failed to get cloudflare txt result");
                    }
                }
            });
        }
    }
}
