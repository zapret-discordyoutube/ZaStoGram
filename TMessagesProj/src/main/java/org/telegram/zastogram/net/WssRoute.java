package org.telegram.zastogram.net;

import org.telegram.messenger.ProxyConnectionEvent;

import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.MtProxyOptions;
import org.telegram.utils.proxy.ProxyWssFallback;
import org.telegram.utils.proxy.WebProxyTransport;
import org.telegram.zastogram.app.NetworkWatch;

/** Whether the accounts go to Telegram through its WebSocket gates: not through a proxy and not over a VPN. */
public final class WssRoute {

    private WssRoute() {
    }

    public static void setWssTransportEnabled() {
        applyWssTransport(SharedConfig.isProxyEnabled() && !ProxyWssFallback.isEngaged());
    }

    // The proxy stays selected in settings; only the native route drops it while
    // ProxyWssFallback probes it in the background.
    public static void applyWssFallbackRoute() {
        WebProxyTransport.stop();
        applyWssTransport(false);
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            ConnectionsManager.native_setProxySettings(a, "", 1080, "", "", "", MtProxyOptions.disabled(), 0, ProxyConnectionEvent.Origin.SETTINGS_CHANGE.wireName);
        }
    }

    public static void applyWssTransport(boolean proxyActive) {
        boolean enabled = SharedConfig.wssTransportEnabled
                && !proxyActive
                && !NetworkWatch.isVpnActive();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            ConnectionsManager.native_setWssTransportEnabled(a, enabled);
        }
    }

    public static boolean isWssTransportActive() {
        return SharedConfig.wssTransportEnabled
                && (!SharedConfig.isProxyEnabled() || ProxyWssFallback.isEngaged())
                && !NetworkWatch.isVpnActive();
    }

    public static boolean supportsCdnFileRedirects() {
        // Public Telegram WebSocket relays address the five regular DCs, not
        // the separate CDN DC ids. With WSS selected, ask the source DC to
        // serve the file through its media relay instead of redirecting it.
        return !isWssTransportActive();
    }
}
