package org.telegram.zastogram.net;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxySettings;

/** How a connection through an MTProto proxy looks from outside: the settings of the proxy screen as the numbers tgnet takes. */
public final class MtProxyModes {

    public static final int MT_PROXY_TLS_PROFILE_AUTO = 0;
    public static final int MT_PROXY_TLS_PROFILE_FIREFOX = 1;
    public static final int MT_PROXY_TLS_PROFILE_ANDROID_CHROME = 2;
    public static final int MT_PROXY_TLS_PROFILE_YANDEX = 3;
    public static final int MT_PROXY_TLS_PROFILE_FIREFOX_ANDROID = 4;
    public static final int MT_PROXY_TLS_PROFILE_ANDROID_OKHTTP = 5;
    public static final int MT_PROXY_TLS_PROFILE_AUTO_ROTATE = 6;
    public static final int MT_PROXY_TLS_PROFILE_CHROME_MODERN = 7;
    public static final int MT_PROXY_CLIENT_HELLO_FRAGMENTATION_OFF = 0;
    public static final int MT_PROXY_CLIENT_HELLO_FRAGMENTATION_SOFT = 1;
    public static final int MT_PROXY_RECORD_SIZING_OFF = 0;
    public static final int MT_PROXY_RECORD_SIZING_CONSERVATIVE = 1;
    public static final int MT_PROXY_RECORD_SIZING_VARIED = 2;
    public static final int MT_PROXY_TIMING_OFF = 0;
    public static final int MT_PROXY_TIMING_GENTLE = 1;
    public static final int MT_PROXY_TIMING_BALANCED = 2;
    public static final int MT_PROXY_STARTUP_COVER_OFF = 0;
    public static final int MT_PROXY_STARTUP_COVER_SOFT = 1;
    public static final int MT_PROXY_STARTUP_COVER_STRICT = 2;
    public static final int MT_PROXY_CONNECTION_PATTERN_OFF = 0;
    public static final int MT_PROXY_CONNECTION_PATTERN_SOFT = 1;
    public static final int MT_PROXY_CONNECTION_PATTERN_QUIET = 2;
    public static final int MT_PROXY_CONNECTION_PATTERN_STRICT = 3;
    public static final int MT_PROXY_CONNECTION_PATTERN_BROWSER = 4;

    private static final String MT_PROXY_TLS_PROFILE_PREFS = "mtproxy_tls_profile";
    private static final String MT_PROXY_TLS_PROFILE_OVERRIDE = "profile_override";

    private MtProxyModes() {
    }

    private static boolean isMtProxySoftMuxEnabled() {
        if (!SharedConfig.mtProxySoftMux) {
            return false;
        }
        SharedPreferences preferences = MessagesController.getGlobalMainSettings();
        if (!preferences.getBoolean("proxy_enabled", false)) {
            return false;
        }
        // Soft mux is an MTProto-proxy policy; a WEB proxy keeps stock Telegram behaviour.
        ProxySettings settings = ProxySettings.fromSharedPreferences(preferences);
        return settings.getType() == ProxySettings.Type.MTPROTO
                && !TextUtils.isEmpty(settings.getAddress())
                && !TextUtils.isEmpty(settings.getSecret());
    }

    // The classic pair of download connections. Soft mux folds it into one; a WEB
    // proxy keeps it as is, because its carrier windows, not the number of
    // connections, bound what is queued.
    public static int getMtProxySoftMuxDownloadConnectionType(int requestIndex) {
        if (isMtProxySoftMuxEnabled()) {
            return ConnectionsManager.ConnectionTypeDownload;
        }
        return (requestIndex & 1) == 0 ? ConnectionsManager.ConnectionTypeDownload : ConnectionsManager.ConnectionTypeDownload2;
    }

    // Upstream's wider download pool (DownloadConnectionsCount, for premium users)
    // is only used on a direct or plain proxy route. Through a WEB proxy or with
    // MTProxy soft mux downloads keep the classic pair.
    public static int limitDownloadConnections(int wanted) {
        if (wanted <= 2) {
            return wanted;
        }
        if (isMtProxySoftMuxEnabled()) {
            return 2;
        }
        SharedPreferences preferences = MessagesController.getGlobalMainSettings();
        if (preferences.getBoolean("proxy_enabled", false)
                && ProxySettings.fromSharedPreferences(preferences).getType() == ProxySettings.Type.WEB) {
            return 2;
        }
        return wanted;
    }

    public static int getMtProxySoftMuxUploadConnectionType(int directConnectionType) {
        if (isMtProxySoftMuxEnabled()) {
            return ConnectionsManager.ConnectionTypeUpload;
        }
        // Through a WEB proxy too: the carrier's adaptive upload window, not
        // the number of upload connections, bounds what waits in front of a
        // chat request (WebProxyEngine).
        return directConnectionType;
    }

    public static int resolveMtProxyClientHelloFragmentationMode() {
        return SharedConfig.mtProxyClientHelloFragmentation
                ? MT_PROXY_CLIENT_HELLO_FRAGMENTATION_SOFT
                : MT_PROXY_CLIENT_HELLO_FRAGMENTATION_OFF;
    }

    public static int resolveMtProxyConnectionPatternMode() {
        int mode = SharedConfig.mtProxyConnectionPatternMode;
        if (mode >= MT_PROXY_CONNECTION_PATTERN_OFF && mode <= MT_PROXY_CONNECTION_PATTERN_BROWSER) {
            return mode;
        }
        return MT_PROXY_CONNECTION_PATTERN_OFF;
    }

    public static int resolveMtProxyRecordSizingMode() {
        int mode = SharedConfig.mtProxyRecordSizingMode;
        if (mode >= MT_PROXY_RECORD_SIZING_OFF && mode <= MT_PROXY_RECORD_SIZING_VARIED) {
            return mode;
        }
        return MT_PROXY_RECORD_SIZING_OFF;
    }

    public static int resolveMtProxyTimingMode() {
        int mode = SharedConfig.mtProxyTimingMode;
        if (mode >= MT_PROXY_TIMING_OFF && mode <= MT_PROXY_TIMING_BALANCED) {
            return mode;
        }
        return MT_PROXY_TIMING_OFF;
    }

    public static int resolveMtProxyStartupCoverMode() {
        int mode = SharedConfig.mtProxyStartupCoverMode;
        if (mode >= MT_PROXY_STARTUP_COVER_OFF && mode <= MT_PROXY_STARTUP_COVER_STRICT) {
            return mode;
        }
        return MT_PROXY_STARTUP_COVER_OFF;
    }

    private static int normalizeMtProxyTlsProfileOverride(int profile) {
        if (profile == MT_PROXY_TLS_PROFILE_AUTO) {
            return MT_PROXY_TLS_PROFILE_AUTO;
        }
        if (profile == MT_PROXY_TLS_PROFILE_AUTO_ROTATE) {
            return MT_PROXY_TLS_PROFILE_AUTO_ROTATE;
        }
        if (profile == MT_PROXY_TLS_PROFILE_CHROME_MODERN
                || profile == MT_PROXY_TLS_PROFILE_ANDROID_CHROME) {
            return MT_PROXY_TLS_PROFILE_AUTO;
        }
        if (profile == MT_PROXY_TLS_PROFILE_FIREFOX
                || profile == MT_PROXY_TLS_PROFILE_YANDEX
                || profile == MT_PROXY_TLS_PROFILE_FIREFOX_ANDROID
                || profile == MT_PROXY_TLS_PROFILE_ANDROID_OKHTTP) {
            return profile;
        }
        return MT_PROXY_TLS_PROFILE_AUTO;
    }

    public static int getMtProxyTlsProfileOverride() {
        SharedPreferences preferences = ApplicationLoader.applicationContext.getSharedPreferences(MT_PROXY_TLS_PROFILE_PREFS, Context.MODE_PRIVATE);
        return normalizeMtProxyTlsProfileOverride(preferences.getInt(MT_PROXY_TLS_PROFILE_OVERRIDE, MT_PROXY_TLS_PROFILE_AUTO));
    }

    public static void setMtProxyTlsProfileOverride(int profile) {
        profile = normalizeMtProxyTlsProfileOverride(profile);
        SharedPreferences preferences = ApplicationLoader.applicationContext.getSharedPreferences(MT_PROXY_TLS_PROFILE_PREFS, Context.MODE_PRIVATE);
        preferences.edit().putInt(MT_PROXY_TLS_PROFILE_OVERRIDE, profile).apply();
    }

    public static int resolveMtProxyTlsProfile(String address, int port, String secret) {
        int override = getMtProxyTlsProfileOverride();
        if (override != MT_PROXY_TLS_PROFILE_AUTO) {
            return override;
        }
        // Keep Android on the same measured-safe default as tdesktop. Exact
        // Chromium-shaped profiles remain available as legacy IDs only and
        // are withheld by the native wire policy as a second line of defence.
        return MT_PROXY_TLS_PROFILE_YANDEX;
    }
}
