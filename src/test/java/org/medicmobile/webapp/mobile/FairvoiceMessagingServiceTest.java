package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.webkit.WebView;

import androidx.test.filters.SdkSuppress;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceMessagingServiceTest {
	private static final String BINDING = "current-binding";
	private static final String RECIPIENT = "org.couchdb.user:recipient";
	private static final String ALICE = "org.couchdb.user:clinic:alice";
	private static final String BOB = "org.couchdb.user:bob";

	private ServiceController<FairvoiceMessagingService> controller;
	private FairvoiceMessagingService service;

	@Before
	public void setUp() {
		ReflectionHelpers.setStaticField(FairvoicePushRegistration.class, "instance", null);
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
	@Config(sdk = {Build.VERSION_CODES.N, Build.VERSION_CODES.N_MR1})
	@SuppressWarnings("deprecation") // Access the previously dispatched alarm PendingIntent.
	public void expiresAndroidSevenAlertsWithoutDismissingReplacementsEarly() throws Exception {
		configureAssociation();
		ShadowAlarmManager alarms = Shadows.shadowOf(service.getSystemService(AlarmManager.class));
		deliver(message(ALICE, "Alice Doe", BINDING));
		ScheduledAlarm original = alarms.peekNextScheduledAlarm();
		assertNotNull(original);
		assertTrue(original.isAllowWhileIdle());
		assertEquals(alert("New message from Alice Doe").getNotification().when + FairvoiceNotificationTaps.LIFETIME_MS,
			original.getTriggerAtMs());

		deliver(message(ALICE, "Alice Doe", BINDING));
		ScheduledAlarm replacement = alarms.peekNextScheduledAlarm();
		assertEquals(1, alarms.getScheduledAlarms().size());
		deliver(message(BOB, "Bob", BINDING));

		original.operation.send();
		Shadows.shadowOf(Looper.getMainLooper()).idle();
		assertEquals(2, notifications().getActiveNotifications().length);

		StatusBarNotification active = alert("New message from Alice Doe");
		Notification expired = active.getNotification();
		expired.when = System.currentTimeMillis() - FairvoiceNotificationTaps.LIFETIME_MS;
		notifications().notify(active.getTag(), active.getId(), expired);
		alarms.fireAlarm(replacement);
		Shadows.shadowOf(Looper.getMainLooper()).idle();
		assertEquals(1, notifications().getActiveNotifications().length);
		assertNotNull(alert("New message from Bob"));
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
	public void showsTwoSendersWithIndependentPrivateTapTargets() throws Exception {
		Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
		configureAssociation();
		RemoteMessage alice = message(ALICE, "Alice Doe", BINDING);
		deliver(alice);
		deliver(message(BOB, "Bob", BINDING));

		assertEquals(2, notifications().getActiveNotifications().length);
		Notification aliceAlert = alert("New message from Alice Doe").getNotification();
		Notification bobAlert = alert("New message from Bob").getNotification();
		assertEquals(Notification.VISIBILITY_PRIVATE, aliceAlert.visibility);
		assertEquals("New message", aliceAlert.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE));
		assertNull(aliceAlert.publicVersion.contentIntent);
		assertNotEquals(aliceAlert.contentIntent, bobAlert.contentIntent);
		assertTap(aliceAlert, ALICE);
		assertTap(bobAlert, BOB);

		new AppNotificationManager(service).cancelTaskNotifications();
		assertEquals(2, notifications().getActiveNotifications().length);

		deliver(message(ALICE, "Alice Doe", BINDING));
		assertEquals(2, notifications().getActiveNotifications().length);
		assertEquals(aliceAlert.contentIntent, alert("New message from Alice Doe").getNotification().contentIntent);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	public void routesTwoServiceIssuedTapsThroughColdAndWarmBridgeDelivery() throws Exception {
		String origin = configureAssociation().getAppUrl();
		deliver(message(ALICE, "Alice Doe", BINDING));
		deliver(message(BOB, "Bob", BINDING));
		Intent aliceTap = savedTap(alert("New message from Alice Doe").getNotification());
		Intent bobTap = savedTap(alert("New message from Bob").getNotification());

		ReflectionHelpers.setStaticField(FairvoicePushRegistration.class, "instance", null);
		FairvoicePushRegistration registration = FairvoicePushRegistration.in(service);
		WebView browser = mock(WebView.class);
		when(browser.isShown()).thenReturn(true);
		Queue<JSONObject> bridge = new ArrayDeque<>();
		try (MockedStatic<WebViewFeature> feature = mockStatic(WebViewFeature.class);
			MockedStatic<WebViewCompat> compat = mockStatic(WebViewCompat.class)) {
			feature.when(() -> WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)).thenReturn(true);
			registration.attach(browser, origin);
			assertTrue(registration.handleNotificationTap(aliceTap));
			registration.pageStarted(browser, origin);
			registration.resume(browser, name -> {});
			registration.handleMessage(bridgeMessage("session"), bridge::add);
			assertEquals("registration", bridge.remove().getString("type"));
			assertTrue(bridge.isEmpty());

			registration.handleMessage(bridgeMessage("ready").put("version", "1"), bridge::add);
			acknowledgeTap(registration, bridge, ALICE);
			assertTrue(registration.handleNotificationTap(aliceTap));
			assertTrue(bridge.isEmpty());

			assertTrue(registration.handleNotificationTap(bobTap));
			acknowledgeTap(registration, bridge, BOB);
			assertTrue(bridge.isEmpty());
			registration.detach(browser);
		}
	}

	private static void acknowledgeTap(FairvoicePushRegistration registration, Queue<JSONObject> bridge, String sender)
		throws JSONException {
		JSONObject envelope = bridge.remove();
		assertEquals("tapped", envelope.getString("type"));
		JSONObject detail = envelope.getJSONObject("detail");
		assertEquals(sender, detail.getString("sender_account_id"));
		registration.handleMessage(bridgeMessage("acknowledge").put("status", "handled")
			.put("delivery_id", detail.getString("delivery_id")), bridge::add);
	}

	private static JSONObject bridgeMessage(String type) throws JSONException {
		return new JSONObject().put("type", type).put("account_id", RECIPIENT).put("recipient_binding", BINDING);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	public void fcmWorkerReturnsAfterPostingBackgroundNotification() throws Exception {
		configureAssociation();
		RemoteMessage message = message(ALICE, "Alice Doe", BINDING);
		FutureTask<Integer> callback = new FutureTask<>(() -> {
			service.onMessageReceived(message);
			return notifications().getActiveNotifications().length;
		});
		Thread worker = new Thread(callback);
		worker.start();
		try {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (worker.isAlive() && worker.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(1);
			}
			assertEquals(Thread.State.WAITING, worker.getState());
			assertEquals(0, notifications().getActiveNotifications().length);
			Shadows.shadowOf(Looper.getMainLooper()).idle();
			assertEquals(1, callback.get(5, TimeUnit.SECONDS).intValue());
		} finally {
			worker.interrupt();
		}
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	public void ignoresDuplicateAfterDismissalAndProcessRecreation() throws Exception {
		configureAssociation();
		RemoteMessage alice = message(ALICE, "Alice Doe", BINDING);
		deliver(alice);
		assertEquals(1, notifications().getActiveNotifications().length);
		notifications().cancelAll();

		controller.destroy();
		ReflectionHelpers.setStaticField(FairvoicePushRegistration.class, "instance", null);
		controller = Robolectric.buildService(FairvoiceMessagingService.class).create();
		service = controller.get();
		deliver(alice);
		assertEquals(0, notifications().getActiveNotifications().length);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	public void clearsAlertsOnChtSignInAndRejectsOldBindingAfterRecreation() throws Exception {
		String origin = configureAssociation().getAppUrl();
		deliver(message(ALICE, "Alice Doe", BINDING));
		assertEquals(1, notifications().getActiveNotifications().length);

		FairvoicePushRegistration registration = FairvoicePushRegistration.in(service);
		WebView browser = mock(WebView.class);
		try (MockedStatic<WebViewFeature> feature = mockStatic(WebViewFeature.class)) {
			registration.attach(browser, origin);
			registration.pageStarted(browser, origin + "/medic/login");
			assertEquals(0, notifications().getActiveNotifications().length);
			registration.detach(browser);
		}

		ReflectionHelpers.setStaticField(FairvoicePushRegistration.class, "instance", null);
		deliver(message(BOB, "Bob", BINDING));
		assertEquals(0, notifications().getActiveNotifications().length);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.O)
	public void rejectsPreviousBindingAndPreviousDeployment() throws Exception {
		RoutedSettingsStore settings = configureAssociation();
		deliver(message(ALICE, "Alice Doe", "previous-binding"));
		assertEquals(0, notifications().getActiveNotifications().length);

		deliver(message(ALICE, "Alice Doe", BINDING));
		assertEquals(1, notifications().getActiveNotifications().length);
		settings.select(settings.routing.backend("cote"), true);
		deliver(message(BOB, "Bob", BINDING));
		assertEquals(1, notifications().getActiveNotifications().length);
		FairvoicePushRegistration.in(service).selectDeployment(settings.getAppUrl());
		assertEquals(0, notifications().getActiveNotifications().length);
	}

	private RoutedSettingsStore configureAssociation() throws Exception {
		LoginRouting routing = LoginRoutingTest.configuration();
		RoutedSettingsStore settings = new RoutedSettingsStore(
			service.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE), routing);
		settings.select(routing.manual, false);
		settings.markAuthenticated();
		service.getSharedPreferences("fairvoice-push-registration", Context.MODE_PRIVATE).edit()
			.putString("deployment", settings.getAppUrl()).putString("account_id", RECIPIENT)
			.putString("recipient_binding", BINDING).commit();
		return settings;
	}

	private NotificationManager notifications() {
		return service.getSystemService(NotificationManager.class);
	}

	private StatusBarNotification alert(String title) {
		return Arrays.stream(notifications().getActiveNotifications())
			.filter(active -> title.contentEquals(active.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE)))
			.findFirst().orElseThrow();
	}

	private void assertTap(Notification notification, String sender) throws JSONException {
		assertTrue(notification.contentIntent.isImmutable());
		Intent tap = savedTap(notification);
		assertEquals(EmbeddedBrowserActivity.class.getName(), tap.getComponent().getClassName());
		assertEquals(FairvoiceMessagingService.OPEN_CONVERSATION, tap.getAction());
		assertNull(tap.getData());
		JSONObject detail = new JSONObject(tap.getStringExtra(FairvoiceMessagingService.TAP_DETAIL));
		assertEquals(sender, detail.getString("sender_account_id"));
		assertEquals(BINDING, detail.getString("recipient_binding"));
	}

	private static Intent savedTap(Notification notification) {
		return Shadows.shadowOf(notification.contentIntent).getSavedIntent();
	}

	private void deliver(RemoteMessage message) {
		service.onMessageReceived(message);
		Shadows.shadowOf(Looper.getMainLooper()).idle();
	}

	private static RemoteMessage message(String sender, String name, String binding) {
		Bundle data = new Bundle();
		data.putString("version", "1");
		data.putString("event", "data_message");
		data.putString("message_id", "data-message:" + UUID.randomUUID());
		data.putString("sender_account_id", sender);
		data.putString("sender_display_name", name);
		data.putString("recipient_binding", binding);
		data.putLong("google.sent_time", System.currentTimeMillis());
		data.putInt("google.ttl", 60);
		return new RemoteMessage(data);
	}

	@Test
	@Config(sdk = Build.VERSION_CODES.TIRAMISU)
	@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
	public void receivesDataCallbackWithNotificationPermissionDenied() throws Exception {
		Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
		assertEquals(PackageManager.PERMISSION_DENIED,
			service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));

		configureAssociation();
		deliver(message(ALICE, "Alice Doe", BINDING));

		assertTrue(ShadowLog.getLogsForTag(BuildConfig.LOG_TAG).stream()
			.anyMatch(entry -> entry.msg.endsWith("Received an FCM message")));
		assertEquals(0, service.getSystemService(NotificationManager.class).getActiveNotifications().length);
	}
}
