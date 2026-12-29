package org.telegram.zastogram.app;

import android.text.TextUtils;

import org.telegram.messenger.PushListenerController;
import org.telegram.messenger.UnifiedPushController;

/** Notifications through a UnifiedPush distributor, for a phone without Google services. */
public final class UnifiedPushProvider implements PushListenerController.IPushListenerServiceProvider {
    public final static UnifiedPushProvider INSTANCE = new UnifiedPushProvider();

    private UnifiedPushProvider() {}

    @Override
    public String getLogTitle() {
        return "UnifiedPush";
    }

    @Override
    public int getPushType() {
        return PushListenerController.PUSH_TYPE_SIMPLE;
    }

    @Override
    public void onRequestPushToken() {
        final String endpoint = UnifiedPushController.savedEndpoint();
        if (!TextUtils.isEmpty(endpoint)) {
            PushListenerController.sendRegistrationToServer(getPushType(), endpoint);
        }
        // The distributor answers a repeated registration with the same endpoint,
        // or with a new one if it moved.
        UnifiedPushController.register();
    }

    @Override
    public boolean hasServices() {
        return UnifiedPushController.findDistributor() != null;
    }
}
