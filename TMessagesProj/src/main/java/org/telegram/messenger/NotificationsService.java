/*
 * This is the source code of Telegram for Android v. 1.3.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;


import org.telegram.tgnet.ConnectionsManager;

public class NotificationsService extends Service {

    private boolean foregroundStarted;

    @Override
    public void onCreate() {
        super.onCreate();
        foregroundStarted = org.telegram.zastogram.app.ConnectionNotification.start(this); // ZaStoGram
        ApplicationLoader.postInitApplication();
        ConnectionsManager.applyBackgroundNetworkPolicyForAllAccounts();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        foregroundStarted = org.telegram.zastogram.app.ConnectionNotification.start(this); // ZaStoGram
        ConnectionsManager.applyBackgroundNetworkPolicyForAllAccounts();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public void onDestroy() {
        super.onDestroy();
        stopForeground(true);
        SharedPreferences preferences = MessagesController.getGlobalNotificationsSettings();
        if (foregroundStarted && preferences.getBoolean("pushService", true)) {
            Intent intent = new Intent("org.telegram.start");
            intent.setPackage(getPackageName());
            sendBroadcast(intent);
        }
    }
}
