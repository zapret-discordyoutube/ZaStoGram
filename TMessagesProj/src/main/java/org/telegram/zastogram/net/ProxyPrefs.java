package org.telegram.zastogram.net;

import static org.telegram.messenger.SharedConfig.*;

import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.ProxyRotationController;

import java.util.Iterator;

/** The settings of proxies and of the WebSocket route in SharedConfig: how they are read, and what older versions left. */
public final class ProxyPrefs {

    private static final int TRANSPORT_LEGACY_PROXY = 0;

    private ProxyPrefs() {
    }

    private static int clampProxyRotationTimeout(int timeoutIndex) {
        if (timeoutIndex < 0 || timeoutIndex >= ProxyRotationController.ROTATION_TIMEOUTS.size()) {
            return ProxyRotationController.DEFAULT_TIMEOUT_INDEX;
        }
        return timeoutIndex;
    }

    private static int clampInt(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        return (value > max) ? max : value;
    }

    public static void load(SharedPreferences preferences) {
        proxyRotationTimeout = clampProxyRotationTimeout(preferences.getInt("proxyRotationTimeout", ProxyRotationController.DEFAULT_TIMEOUT_INDEX));
        mtProxyClientHelloFragmentation = preferences.getBoolean("mtProxyClientHelloFragmentation", false);
        mtProxySoftMux = preferences.getBoolean("mtProxySoftMux", true);
        mtProxyConnectionPatternMode = clampInt(preferences.getInt("mtProxyConnectionPatternMode", 0), 0, 4);
        mtProxyRecordSizingMode = clampInt(preferences.getInt("mtProxyRecordSizingMode", 0), 0, 2);
        mtProxyTimingMode = clampInt(preferences.getInt("mtProxyTimingMode", 0), 0, 2);
        mtProxyStartupCoverMode = clampInt(preferences.getInt("mtProxyStartupCoverMode", 0), 0, 2);
        // WSS включён по умолчанию: на большинстве сетей он и нужен, а там,
        // где релей датацентра закрыт, транспорт сам отходит на прямое
        // соединение для этого датацентра. Осознанный выбор пользователя
        // сохраняется: если тумблер уже трогали, берётся его значение.
        final boolean hasWssToggle = preferences.contains("wssTransportEnabled");
        wssTransportEnabled = hasWssToggle
                ? preferences.getBoolean("wssTransportEnabled", true)
                : preferences.getInt("wssTransportMode", TRANSPORT_LEGACY_PROXY) != TRANSPORT_LEGACY_PROXY
                        || !preferences.contains("wssTransportMode");
        if (!hasWssToggle
                || preferences.contains("wssTransportMode")
                || preferences.contains("wssHost")
                || preferences.contains("wssPort")
                || preferences.contains("wssPath")
                || preferences.contains("wssUseForMiniApps")
                || preferences.contains("wss_default_applied")) {
            preferences.edit()
                    .putBoolean("wssTransportEnabled", wssTransportEnabled)
                    .remove("wssTransportMode")
                    .remove("wssHost")
                    .remove("wssPort")
                    .remove("wssPath")
                    .remove("wssUseForMiniApps")
                    .remove("wss_default_applied")
                    .apply();
        }
        // Selecting a proxy used to clear this toggle silently; now a proxy only
        // suspends WSS, so give those users their WSS fallback back once.
        if (!preferences.getBoolean("wssProxyDecoupled", false)) {
            wssTransportEnabled = true;
            preferences.edit()
                    .putBoolean("wssTransportEnabled", true)
                    .putBoolean("wssProxyDecoupled", true)
                    .apply();
        }
        // Экспериментально и потому выключено по умолчанию: TURN-серверы звонка
        // сервер отдаёт как UDP, а дублирование их в TCP и TLS помогает только
        // там, где UDP режут, и ощутимо стоит в качестве связи.
        callRelayTcpTlsEnabled = preferences.getBoolean("callRelayTcpTlsEnabled", false);
        naiveWebAppsEnabled = preferences.getBoolean("naiveWebAppsEnabled", false);
    }

    public static void save(SharedPreferences.Editor editor) {
        proxyRotationTimeout = clampProxyRotationTimeout(proxyRotationTimeout);
            editor.putInt("proxyRotationTimeout", proxyRotationTimeout);
            editor.putBoolean("mtProxyClientHelloFragmentation", mtProxyClientHelloFragmentation);
            editor.putBoolean("mtProxySoftMux", mtProxySoftMux);
            editor.putInt("mtProxyConnectionPatternMode", mtProxyConnectionPatternMode);
            editor.putInt("mtProxyRecordSizingMode", mtProxyRecordSizingMode);
            editor.putInt("mtProxyTimingMode", mtProxyTimingMode);
            editor.putInt("mtProxyStartupCoverMode", mtProxyStartupCoverMode);
            editor.putBoolean("wssTransportEnabled", wssTransportEnabled);
            editor.putBoolean("callRelayTcpTlsEnabled", callRelayTcpTlsEnabled);
            editor.putBoolean("naiveWebAppsEnabled", naiveWebAppsEnabled);
    }

    /** The local proxies that older versions added by themselves. */
    public static void dropOldLocalProxies(SharedPreferences preferences) {
        removeGeneratedLocalProxy(preferences);
        if (preferences.contains("wss_socks_proxy_ip")
                || preferences.contains("wss_socks_proxy_port")
                || preferences.contains("wss_socks_proxy_user")
                || preferences.contains("wss_socks_proxy_pass")) {
            preferences.edit()
                    .remove("wss_socks_proxy_ip")
                    .remove("wss_socks_proxy_port")
                    .remove("wss_socks_proxy_user")
                    .remove("wss_socks_proxy_pass")
                    .apply();
        }
    }

    private static void removeGeneratedLocalProxy(SharedPreferences preferences) {
        if (!preferences.getBoolean("default_proxy_added", false)) {
            return;
        }
        boolean changed = false;
        boolean removedActiveProxy = false;
        for (Iterator<ProxyInfo> iterator = proxyList.iterator(); iterator.hasNext();) {
            ProxyInfo existing = iterator.next();
            if (existing != null && "127.0.0.1".equals(existing.settings.getAddress())
                    && existing.settings.getPort() == 1353 && TextUtils.isEmpty(existing.settings.getSecret())) {
                if (currentProxy == existing) {
                    currentProxy = null;
                    removedActiveProxy = true;
                }
                iterator.remove();
                changed = true;
            }
        }
        SharedPreferences.Editor editor = preferences.edit().remove("default_proxy_added");
        if (removedActiveProxy) {
            editor.putBoolean("proxy_enabled", false)
                    .putString("proxy_ip", "")
                    .putString("proxy_user", "")
                    .putString("proxy_pass", "")
                    .putString("proxy_secret", "")
                    .putInt("proxy_port", 1080);
        }
        editor.apply();
        if (changed) {
            saveProxyList();
        }
    }
}
