package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.trace;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

public class FairvoiceMessagingService extends FirebaseMessagingService {
	static final String CHANNEL_ID = "incoming_messages";
	static final String NOTIFICATION_TAG_PREFIX = "incoming_message:";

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
		FairvoicePushRegistration registration = FairvoicePushRegistration.in(this);
		if (!registration.matchesBinding(message.getData().get("recipient_binding"))) { return; }
		registration.receiveMessage(message.getData(), message.getSentTime(), message.getTtl());
	}

	@Override
	public void onNewToken(@NonNull String token) {
		FairvoicePushRegistration.in(this).receiveToken(token);
	}
}
