package org.telegram.zastogram.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;

import java.util.Objects;

/**
 * Tells the connections about a change of the network: once for a burst of system callbacks, and only when something
 * that matters is different. Telegram told them on every broadcast.
 */
public final class NetworkWatch {

    private static final long DEBOUNCE_MS = 250;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final Runnable publish = NetworkWatch::publish;
    private static Snapshot lastPublished;

    private NetworkWatch() {
    }

    /** @return the callback, for ApplicationLoader.networkCallback: with it set Telegram registers none of its own */
    public static ConnectivityManager.NetworkCallback start(ConnectivityManager manager) {
        final ConnectivityManager.NetworkCallback callback = new Callback();
        manager.registerDefaultNetworkCallback(callback);
        schedule();
        return callback;
    }

    /** @return true: the change is taken care of */
    public static boolean schedule() {
        handler.removeCallbacks(publish);
        handler.postDelayed(publish, DEBOUNCE_MS);
        return true;
    }

    public static boolean isVpnActive() {
        try {
            final ConnectivityManager manager = manager();
            final Network active = manager.getActiveNetwork();
            final NetworkCapabilities capabilities = active != null ? manager.getNetworkCapabilities(active) : null;
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return true;
            }
            final NetworkInfo info = manager.getActiveNetworkInfo();
            return info != null && info.getType() == ConnectivityManager.TYPE_VPN;
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    private static ConnectivityManager manager() {
        return (ConnectivityManager) ApplicationLoader.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private static void publish() {
        Network active = null;
        try {
            final ConnectivityManager manager = manager();
            ApplicationLoader.currentNetworkInfo = manager.getActiveNetworkInfo();
            active = manager.getActiveNetwork();
        } catch (Throwable ignore) {
            ApplicationLoader.currentNetworkInfo = null;
        }
        ApplicationLoader.resetNetworkType();
        final Snapshot snapshot = new Snapshot(active != null ? active.getNetworkHandle() : 0);
        if (snapshot.sameAs(lastPublished)) {
            return;
        }
        lastPublished = snapshot;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            ConnectionsManager.getInstance(a).checkConnection();
            FileLoader.getInstance(a).onNetworkChanged(snapshot.slow);
        }
    }

    private static final class Snapshot {
        final long handle;
        final boolean online = ApplicationLoader.isNetworkOnline();
        final boolean vpn = isVpnActive();
        final int type = ApplicationLoader.getCurrentNetworkType();
        final boolean slow = ApplicationLoader.isConnectionSlow();

        Snapshot(long handle) {
            this.handle = handle;
        }

        boolean sameAs(Snapshot other) {
            return other != null && handle == other.handle && online == other.online && vpn == other.vpn
                    && type == other.type && slow == other.slow;
        }
    }

    private static final class Callback extends ConnectivityManager.NetworkCallback {
        private static final int[] WATCHED = {
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
        };

        private Network network;
        private long state;

        @Override
        public void onAvailable(@NonNull Network network) {
            schedule();
        }

        /** Comes every few seconds with the strength of the signal, in the background too: that changes nothing here. */
        @Override
        public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities capabilities) {
            long state = 0;
            for (int transport = 0; transport <= 4; transport++) {
                state = state << 1 | (capabilities.hasTransport(transport) ? 1 : 0);
            }
            for (int capability : WATCHED) {
                state = state << 1 | (capabilities.hasCapability(capability) ? 1 : 0);
            }
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                // 2G, 3G, LTE: the power of four of the speed is enough to see one replace another
                state = state << 6 | (32 - Integer.numberOfLeadingZeros(capabilities.getLinkDownstreamBandwidthKbps())) / 2;
            }
            if (this.state != state || !Objects.equals(this.network, network)) {
                this.state = state;
                this.network = network;
                schedule();
            }
        }

        @Override
        public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties linkProperties) {
            schedule();
        }

        @Override
        public void onLost(@NonNull Network network) {
            this.network = null;
            schedule();
        }
    }
}
