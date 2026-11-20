package org.medicmobile.webapp.mobile;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;

/** Removes incoming message notifications on Android versions without native notification timeouts. */
public class FairvoiceNotificationExpiry extends BroadcastReceiver {
	@SuppressLint("MissingPermission") // Exact alarms require permission starting on Android 12.
	static void schedule(Context context, String tag, long expiresAt) {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { return; }
		// The tag is part of the PendingIntent identity, so a replacement updates only its own alarm.
		Intent intent = new Intent(context, FairvoiceNotificationExpiry.class)
			.setData(new Uri.Builder().scheme("fairvoice-notification").appendPath(tag).build());
		PendingIntent expiry = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
		context.getSystemService(AlarmManager.class).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, expiresAt, expiry);
	}

	@Override
	public void onReceive(Context context, Intent intent) {
		Uri data = intent.getData();
		if (data == null) { return; }
		String tag = data.getLastPathSegment();
		if (tag == null || !tag.startsWith(FairvoiceMessagingService.NOTIFICATION_TAG_PREFIX)) { return; }

		NotificationManager manager = context.getSystemService(NotificationManager.class);
		long now = System.currentTimeMillis();
		for (StatusBarNotification active : manager.getActiveNotifications()) {
			// An alarm already dispatched before replacement can still reach this receiver.
			if (tag.equals(active.getTag())
				&& now >= active.getNotification().when + FairvoiceNotificationTaps.LIFETIME_MS) {
				manager.cancel(tag, active.getId());
			}
		}
	}
}
