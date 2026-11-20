package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.webkit.WebView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;

@RunWith(RobolectricTestRunner.class)
public class FairvoicePushRegistrationTest {
	private static final String PREFS = "push-registration-test";
	private static final String ORIGIN = "https://fairvoice.example";
	private static final String ALICE = "org.couchdb.user:alice";
	private static final String BOB = "org.couchdb.user:bob";
	private static final String BINDING = "alice-binding";

	private final Queue<JSONObject> replies = new ArrayDeque<>();
	private Context context;
	private FairvoicePushRegistration registration;

	@Before
	public void setUp() {
		context = RuntimeEnvironment.getApplication();
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit();
		registration = new FairvoicePushRegistration(context, PREFS);
		registration.selectDeployment(ORIGIN);
	}

	@Test
	public void rotatesTokensBeforeAndAfterSignInInAcknowledgementOrder() throws JSONException {
		token("first-token");
		assertTrue(replies.isEmpty());
		start(ALICE);
		JSONObject first = request("register");
		assertEquals(1, body(first).getLong("generation"));
		assertTrue(body(first).getString("installation_key").matches("[a-f0-9]{64}"));
		assertEquals("first-token", body(first).getString("fcm_token"));

		token("second-token");
		assertTrue(replies.isEmpty());
		result(first, 200, BINDING);
		JSONObject second = request("refresh");
		assertPair(second, "first-token", "second-token");

		token("third-token");
		assertTrue(replies.isEmpty());
		result(second, 200, BINDING);
		assertPair(request("refresh"), "second-token", "third-token");
	}

	@Test
	public void retriesInitialRegistrationWithSameGenerationAndTokenAfterRecreation() throws JSONException {
		start(ALICE);
		token("first-token");
		JSONObject original = request("register");

		registration = new FairvoicePushRegistration(context, PREFS);
		registration.selectDeployment(ORIGIN);
		token("rotated-token");
		start(ALICE);
		JSONObject replay = request("register");
		assertNotEquals(original.getString("id"), replay.getString("id"));
		assertEquals(body(original).toString(), body(replay).toString());

		result(replay, 200, BINDING);
		assertPair(request("refresh"), "first-token", "rotated-token");
	}

	@Test
	public void retriesTheSameRefreshPairAndRecoversFromAConflict() throws JSONException {
		registerAlice();
		token("second-token");
		JSONObject original = request("refresh");
		token("latest-token");
		result(original, 0, null);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
		JSONObject replay = request("refresh");
		assertEquals(body(original).toString(), body(replay).toString());

		result(replay, 409, null);
		assertFalse(registration.matchesBinding(BINDING));
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
		JSONObject replacement = request("register");
		assertEquals(2, body(replacement).getLong("generation"));
		assertEquals("latest-token", body(replacement).getString("fcm_token"));
	}

	@Test
	public void offlineLogoutClearsTheBindingBeforeUnregisterAndIgnoresLateResponses() throws JSONException {
		JSONObject first = registerAlice();
		token("second-token");
		JSONObject staleRefresh = request("refresh");

		registration.handleMessage(new JSONObject().put("type", "logout"), replies::add);
		assertFalse(registration.matchesBinding(BINDING));
		assertFalse(new FairvoicePushRegistration(context, PREFS).matchesBinding(BINDING));
		JSONObject unregister = request("unregister");
		assertEquals(ALICE, unregister.getString("account_id"));
		assertEquals(BINDING, body(unregister).getString("recipient_binding"));
		result(staleRefresh, 200, BINDING);
		assertFalse(registration.matchesBinding(BINDING));

		result(unregister, 0, null);
		assertEquals("signed_out", replies.remove().getString("type"));
		start(ALICE);
		JSONObject signIn = request("register");
		assertEquals(2, body(signIn).getLong("generation"));
		assertEquals(body(first).getString("installation_key"), body(signIn).getString("installation_key"));
	}

	@Test
	public void accountAndDeploymentSwitchesRejectLatePushAndRegistrationResponses() throws JSONException {
		registerAlice();
		token("second-token");
		JSONObject staleRefresh = request("refresh");

		start(BOB);
		assertFalse(registration.matchesBinding(BINDING));
		JSONObject bob = request("register");
		assertEquals(BOB, bob.getString("account_id"));
		assertEquals(2, body(bob).getLong("generation"));
		result(staleRefresh, 200, BINDING);
		result(bob, 200, "bob-binding");
		assertTrue(registration.matchesBinding("bob-binding"));
		assertFalse(registration.matchesBinding(BINDING));

		registration.selectDeployment("https://other.example");
		assertFalse(registration.matchesBinding("bob-binding"));
		replies.clear();
		start(BOB);
		assertEquals(3, body(request("register")).getLong("generation"));
	}

	@Test
	public void foregroundAlertsOnceAndWaitsForCurrentPageReadiness() throws JSONException {
		WebView browser = mock(WebView.class);
		when(browser.isShown()).thenReturn(true);
		try (MockedStatic<WebViewFeature> feature = mockStatic(WebViewFeature.class);
			MockedStatic<WebViewCompat> compat = mockStatic(WebViewCompat.class)) {
			feature.when(() -> WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)).thenReturn(true);
			registration.attach(browser, ORIGIN);
			registration.pageStarted(browser, ORIGIN);
			registerAlice();
			List<String> banners = new ArrayList<>();
			registration.resume(browser, banners::add);

			Map<String, String> data = Map.of("version", "1", "event", "data_message", "recipient_binding", BINDING,
				"message_id", "data-message:550e8400-e29b-41d4-a716-446655440000",
				"sender_account_id", BOB, "sender_display_name", "Bob");
			long sent = System.currentTimeMillis();
			registration.receiveMessage(data, sent, 60);
			registration.receiveMessage(data, sent, 60);
			shadowOf(Looper.getMainLooper()).idle();
			assertEquals(List.of("Bob"), banners);
			assertTrue(replies.isEmpty());

			JSONObject ready = new JSONObject().put("type", "ready").put("version", "1").put("account_id", ALICE);
			registration.handleMessage(ready.put("recipient_binding", "old-binding"), replies::add);
			assertTrue(replies.isEmpty());
			registration.handleMessage(ready.put("recipient_binding", BINDING), replies::add);
			JSONObject receipt = replies.remove();
			assertEquals("received", receipt.getString("type"));
			String deliveryId = receipt.getJSONObject("detail").getString("delivery_id");
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
			assertEquals(deliveryId, replies.remove().getJSONObject("detail").getString("delivery_id"));

			registration.handleMessage(new JSONObject().put("type", "acknowledge").put("account_id", ALICE)
				.put("recipient_binding", BINDING).put("delivery_id", deliveryId).put("status", "handled"), replies::add);
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
			assertTrue(replies.isEmpty());

			registration.pause(browser);
			registration.receiveMessage(data, sent, 60);
			shadowOf(Looper.getMainLooper()).idle();
			assertEquals(2, banners.size()); // One presentation and one dismissal.
			assertTrue(replies.isEmpty());
		}
	}

	@Test
	public void coldTapWaitsThroughLoginAndRecreationAndWarmTapUsesCurrentDocument() throws JSONException {
		registerAlice();
		Intent coldTap = issueTap("cold");
		registration = new FairvoicePushRegistration(context, PREFS);
		WebView browser = mock(WebView.class);
		when(browser.isShown()).thenReturn(true);
		try (MockedStatic<WebViewFeature> feature = mockStatic(WebViewFeature.class);
			MockedStatic<WebViewCompat> compat = mockStatic(WebViewCompat.class)) {
			feature.when(() -> WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)).thenReturn(true);
			registration.attach(browser, ORIGIN);
			assertTrue(registration.handleNotificationTap(coldTap));
			registration.pageStarted(browser, ORIGIN + "/medic/login");
			registration.resume(browser, name -> {});
			assertTrue(replies.isEmpty());

			registration.detach(browser);
			registration = new FairvoicePushRegistration(context, PREFS);
			registration.attach(browser, ORIGIN);
			registration.pageStarted(browser, ORIGIN);
			registration.resume(browser, name -> {});
			start(ALICE);
			replies.clear();
			ready("previous-binding");
			assertTrue(replies.isEmpty());
			ready(BINDING);
			assertTapped("cold");

			registration.handleNotificationTap(coldTap);
			assertTrue(replies.isEmpty());
			acknowledgeTap("cold", "retry");
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
			assertTapped("cold");
			acknowledgeTap("cold", "handled");
			registration.handleNotificationTap(coldTap);
			assertTrue(replies.isEmpty());

			registration.handleNotificationTap(issueTap("warm"));
			assertTapped("warm");
			acknowledgeTap("warm", "discarded");
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
			assertTrue(replies.isEmpty());
			registration.detach(browser);
		}
	}

	@Test
	public void discardsQueuedTapWhenDifferentAccountSignsIn() throws JSONException {
		registerAlice();
		registration.handleNotificationTap(issueTap("old"));
		start(BOB);
		assertFalse(registration.matchesBinding(BINDING));
		FairvoiceNotificationTaps taps = new FairvoiceNotificationTaps(context, PREFS + "-taps");
		assertTrue(taps.pending(BINDING, System.currentTimeMillis()).isEmpty());
	}

	private Intent issueTap(String id) throws JSONException {
		JSONObject detail = new JSONObject().put("recipient_binding", BINDING).put("delivery_id", id)
			.put("sender_account_id", BOB);
		FairvoiceNotificationTaps taps = new FairvoiceNotificationTaps(context, PREFS + "-taps");
		assertTrue(taps.issue(detail, System.currentTimeMillis()));
		// Only the native journal supplies routing details.
		JSONObject extra = new JSONObject().put("delivery_id", id).put("sender_account_id", ALICE);
		return new Intent(FairvoiceMessagingService.OPEN_CONVERSATION)
			.putExtra(FairvoiceMessagingService.TAP_DETAIL, extra.toString());
	}

	private void ready(String binding) throws JSONException {
		registration.handleMessage(new JSONObject().put("type", "ready").put("version", "1")
			.put("account_id", ALICE).put("recipient_binding", binding), replies::add);
	}

	private void assertTapped(String id) throws JSONException {
		JSONObject event = replies.remove();
		assertEquals("tapped", event.getString("type"));
		JSONObject detail = event.getJSONObject("detail");
		assertEquals(id, detail.getString("delivery_id"));
		assertEquals(BOB, detail.getString("sender_account_id"));
	}

	private void acknowledgeTap(String id, String status) throws JSONException {
		registration.handleMessage(new JSONObject().put("type", "acknowledge").put("account_id", ALICE)
			.put("recipient_binding", BINDING).put("delivery_id", id).put("status", status), replies::add);
	}

	@Test
	public void rejectsBindingWhenTheAuthenticatedAccountDoesNotMatch() throws JSONException {
		registerAlice();
		token("second-token");
		result(request("refresh"), 412, null);
		assertFalse(registration.matchesBinding(BINDING));
		replies.clear();
		token("third-token");
		assertTrue(replies.isEmpty());
	}

	private JSONObject registerAlice() throws JSONException {
		token("first-token");
		start(ALICE);
		JSONObject initial = request("register");
		result(initial, 200, BINDING);
		assertTrue(registration.matchesBinding(BINDING));
		replies.clear();
		return initial;
	}

	private void start(String account) throws JSONException {
		registration.handleMessage(new JSONObject().put("type", "session").put("account_id", account), replies::add);
	}

	private void token(String value) {
		registration.receiveToken(value);
		shadowOf(Looper.getMainLooper()).idle();
	}

	private void result(JSONObject request, int status, String binding) throws JSONException {
		registration.handleMessage(new JSONObject().put("type", "result").put("id", request.getString("id"))
			.put("status", status).put("recipient_binding", binding), replies::add);
	}

	private JSONObject request(String operation) throws JSONException {
		JSONObject reply = replies.remove();
		while ("registration".equals(reply.getString("type"))) { reply = replies.remove(); }
		assertEquals("request", reply.getString("type"));
		assertEquals(operation, reply.getString("operation"));
		return reply;
	}

	private static JSONObject body(JSONObject request) throws JSONException {
		return request.getJSONObject("body");
	}

	private static void assertPair(JSONObject request, String previous, String latest) throws JSONException {
		assertEquals(BINDING, body(request).getString("recipient_binding"));
		assertEquals(previous, body(request).getString("previous_fcm_token"));
		assertEquals(latest, body(request).getString("fcm_token"));
	}
}
