package org.telegram.zastogram.app;

import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.SharedConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxyWssFallback;

public final class LoginDiagnostics {

    private LoginDiagnostics() {
    }

    private static String stateName(int state) {
        switch (state) {
            case ConnectionsManager.ConnectionStateConnecting:
                return "connecting";
            case ConnectionsManager.ConnectionStateWaitingForNetwork:
                return "waiting_for_network";
            case ConnectionsManager.ConnectionStateConnected:
                return "connected";
            case ConnectionsManager.ConnectionStateConnectingToProxy:
                return "connecting_to_proxy";
            case ConnectionsManager.ConnectionStateUpdating:
                return "updating";
            default:
                return "unknown_" + state;
        }
    }

    /**
     * One-line snapshot of how this install reaches Telegram: connection state,
     * datacenter and which transport (proxy, WSS, VPN) is active. It is shown
     * with login failures so that a tester can report what the login screen
     * was doing instead of only "it does not log in".
     */
    public static String describe(int account, boolean full) {
        final StringBuilder sb = new StringBuilder();
        try {
            final ConnectionsManager connectionsManager = ConnectionsManager.getInstance(account);
            sb.append("state=").append(stateName(connectionsManager.getConnectionState()));
            sb.append("; dc=").append(connectionsManager.getCurrentDatacenterId());
            String proxy = "none";
            final SharedConfig.ProxyInfo proxyInfo = SharedConfig.currentProxy;
            if (SharedConfig.isProxyEnabled() && proxyInfo != null && proxyInfo.settings != null) {
                proxy = proxyInfo.isWebProxy() ? "web" : TextUtils.isEmpty(proxyInfo.settings.getSecret()) ? "socks5" : "mtproxy";
                if (ProxyWssFallback.isEngaged()) {
                    proxy += "(wss_fallback)";
                }
            }
            sb.append("; proxy=").append(proxy);
            sb.append("; wss=").append(org.telegram.zastogram.net.WssRoute.isWssTransportActive() ? "on" : SharedConfig.wssTransportEnabled ? "suspended" : "off");
            if (full) {
                sb.append("; vpn=").append(NetworkWatch.isVpnActive() ? "yes" : "no");
                sb.append("; network=").append(ApplicationLoader.isNetworkOnline() ? "online" : "offline");
                sb.append("; build=").append(BuildVars.BUILD_VERSION_STRING);
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return sb.toString();
    }
}
