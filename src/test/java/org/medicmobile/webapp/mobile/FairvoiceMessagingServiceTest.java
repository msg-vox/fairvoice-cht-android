package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.test.filters.SdkSuppress;

import com.google.firebase.messaging.RemoteMessage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceMessagingServiceTest {
	private ServiceController<FairvoiceMessagingService> controller;
	private FairvoiceMessagingService service;

	@Before
	public void setUp() {
		controller = Robolectric.buildService(FairvoiceMessagingService.class).create();
		service = controller.get();
	}

	@After
	public void tearDown() {
		controller.destroy();
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.N)
	public void startsBeforeNotificationChannelsAreSupported() {
		assertNotNull(service);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
	public void createsIncomingMessagesChannel() {
		NotificationManager manager = service.getSystemService(NotificationManager.class);
		NotificationChannel channel = manager.getNotificationChannel(FairvoiceMessagingService.CHANNEL_ID);
		assertEquals(service.getString(R.string.incoming_messages_channel_name), channel.getName());
		assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.getImportance());
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.TIRAMISU)
	@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
	public void receivesDataCallbackWithNotificationPermissionDenied() {
		Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
		assertEquals(PackageManager.PERMISSION_DENIED,
			service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));

		service.onMessageReceived(new RemoteMessage.Builder("test").addData("v", "1").build());

		assertTrue(ShadowLog.getLogsForTag(BuildConfig.LOG_TAG).stream()
			.anyMatch(entry -> entry.msg.endsWith("Received an FCM message")));
		assertEquals(0, service.getSystemService(NotificationManager.class).getActiveNotifications().length);
	}
}
