package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.trace;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.text.BidiFormatter;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONObject;

public class FairvoiceMessagingService extends FirebaseMessagingService {
	static final String CHANNEL_ID = "incoming_messages";
	static final String NOTIFICATION_TAG_PREFIX = "incoming_message:";
	static final String OPEN_CONVERSATION = "org.medicmobile.webapp.mobile.OPEN_DATA_CONVERSATION";
	static final String TAP_DETAIL = "data_message_detail";

	@Override
	public void onCreate() {
		super.onCreate();
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			NotificationChannel channel = new NotificationChannel(
				CHANNEL_ID, getString(R.string.incoming_messages_channel_name), NotificationManager.IMPORTANCE_DEFAULT);
			getSystemService(NotificationManager.class).createNotificationChannel(channel);
		}
	}

	@Override
	public void onMessageReceived(@NonNull RemoteMessage message) {
		trace(this, "Received an FCM message");
		if (message.getNotification() != null) { return; }
		FairvoicePushRegistration.in(this).receiveMessage(message.getData(), message.getSentTime(), message.getTtl());
	}

	static void showNotification(Context context, JSONObject detail, FairvoiceNotificationTaps taps) {
		NotificationManager manager = context.getSystemService(NotificationManager.class);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
			&& ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
				!= PackageManager.PERMISSION_GRANTED) {
			return;
		}
		long issuedAt = System.currentTimeMillis();
		if (!manager.areNotificationsEnabled() || !taps.issue(detail, issuedAt)) { return; }

		String conversation = new Uri.Builder()
			.appendPath(detail.optString("recipient_binding"))
			.appendPath(detail.optString("sender_account_id")).toString();
		// Categories participate in PendingIntent identity without passing a URL to the WebView.
		Intent tap = new Intent(context, EmbeddedBrowserActivity.class).setAction(OPEN_CONVERSATION)
			.addCategory(NOTIFICATION_TAG_PREFIX + conversation).putExtra(TAP_DETAIL, detail.toString());
		PendingIntent pendingTap = PendingIntent.getActivity(context, 0, tap,
			PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
		String sender = BidiFormatter.getInstance()
			.unicodeWrap(detail.optString("sender_display_name").trim().replaceAll("\\s+", " "));
		NotificationCompat.Builder publicVersion = notification(context)
			.setContentTitle(context.getString(R.string.incoming_message_public))
			.setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
		String tag = NOTIFICATION_TAG_PREFIX + conversation;
		FairvoiceNotificationExpiry.schedule(context, tag, issuedAt + FairvoiceNotificationTaps.LIFETIME_MS);
		manager.notify(tag, 0, notification(context)
			.setWhen(issuedAt)
			.setContentTitle(context.getString(R.string.incoming_message_from, sender))
			.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
			.setPublicVersion(publicVersion.build())
			.setContentIntent(pendingTap)
			.setAutoCancel(true)
			.setTimeoutAfter(FairvoiceNotificationTaps.LIFETIME_MS)
			.build());
	}

	private static NotificationCompat.Builder notification(Context context) {
		return new NotificationCompat.Builder(context, CHANNEL_ID)
			.setSmallIcon(R.drawable.ic_notification)
			.setCategory(NotificationCompat.CATEGORY_MESSAGE)
			.setPriority(NotificationCompat.PRIORITY_DEFAULT);
	}

	@Override
	public void onNewToken(@NonNull String token) {
		FairvoicePushRegistration.in(this).receiveToken(token);
	}
}
