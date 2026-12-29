package org.telegram.zastogram.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.LaunchActivity;

/** The notification that keeps the background connection alive: from Android 8 on the service must be a foreground one. */
public final class ConnectionNotification {

    private static final int NOTIFICATION_ID = 39;
    private static final String CHANNEL_ID = "background_connection";

    private ConnectionNotification() {
    }

    /** @return true: the service is in the foreground */
    public static boolean start(Service service) {
        try {
            NotificationManager notificationManager = (NotificationManager) service.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notificationManager != null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        LocaleController.getString(R.string.NotificationsBackgroundConnectionChannel),
                        NotificationManager.IMPORTANCE_LOW
                );
                channel.setDescription(LocaleController.getString(R.string.NotificationsBackgroundConnectionChannelInfo));
                channel.setShowBadge(false);
                notificationManager.createNotificationChannel(channel);
            }

            Intent launchIntent = new Intent(service, LaunchActivity.class);
            launchIntent.setAction(Intent.ACTION_MAIN);
            launchIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            PendingIntent contentIntent = PendingIntent.getActivity(
                    service,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            NotificationCompat.Builder builder = new NotificationCompat.Builder(service, CHANNEL_ID)
                    .setSmallIcon(R.drawable.notification)
                    .setContentTitle(LocaleController.getString(R.string.AppName))
                    .setContentText(LocaleController.getString(R.string.NotificationsBackgroundConnectionActive))
                    .setContentIntent(contentIntent)
                    .setCategory(NotificationCompat.CATEGORY_SERVICE)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false);
            service.startForeground(NOTIFICATION_ID, builder.build());
            return true;
        } catch (Throwable error) {
            FileLog.e(error);
            service.stopSelf();
            return false;
        }
    }
}
