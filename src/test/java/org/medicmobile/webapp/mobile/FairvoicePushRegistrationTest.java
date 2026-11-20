package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.time.Duration;
import java.util.ArrayDeque;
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
