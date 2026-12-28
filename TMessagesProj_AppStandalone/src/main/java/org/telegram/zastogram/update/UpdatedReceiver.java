package org.telegram.zastogram.update;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationsController;
import org.telegram.messenger.R;
import org.telegram.zastogram.app.ApkInstall;

/** The app was updated: the service of the background connection starts again, and a notification opens the new version. */
public final class UpdatedReceiver extends BroadcastReceiver {

    private static final int NOTIFICATION_ID = 239_001;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            return;
        }
        ApplicationLoader.startPushService();
        if (!ApkInstall.takeUpdated(context)) {
            return;
        }
        final Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launch == null) {
            return;
        }
        try {
            NotificationsController.checkOtherNotificationsChannel();
            final Notification notification = new NotificationCompat.Builder(context, NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
                .setSmallIcon(R.drawable.notification)
                .setContentTitle("ZaStoGram обновлён")
                .setContentText("Нажмите, чтобы открыть")
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification);
        } catch (SecurityException e) {
            FileLog.e(e); // the person has not allowed notifications
        }
    }
}
