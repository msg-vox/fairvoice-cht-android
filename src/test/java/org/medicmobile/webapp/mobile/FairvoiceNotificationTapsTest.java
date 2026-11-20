package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceNotificationTapsTest {
	private static final String BINDING = "binding";
	private static final String STORE = "notification-tap-test";
	private static final long NOW = 1000;

	@Test
	public void retainsOnlyExplicitTapsAcrossRecreationAndConsumesAcknowledgedTargets() throws JSONException {
		FairvoiceNotificationTaps taps = journal();
		assertTrue(taps.issue(target("first"), NOW));
		assertTrue(taps.pending(BINDING, NOW).isEmpty());
		taps.activate("unknown", BINDING, NOW);
		assertTrue(taps.pending(BINDING, NOW).isEmpty());

		taps.activate("first", BINDING, NOW);
		taps = journal();
		assertTrue(taps.issue(target("second"), NOW));
		taps.activate("first", BINDING, NOW);
		assertEquals("first", taps.pending(BINDING, NOW).get(0).getString("delivery_id"));
		assertTrue(taps.acknowledge("first", BINDING, NOW));
		taps.activate("first", BINDING, NOW);
		assertTrue(taps.pending(BINDING, NOW).isEmpty());
	}

	@Test
	public void dropsSupersededExpiredAndMismatchedTargets() throws JSONException {
		FairvoiceNotificationTaps taps = journal();
		assertTrue(taps.issue(target("old"), NOW));
		assertTrue(taps.issue(target("latest"), NOW));
		taps.activate("old", BINDING, NOW);
		assertTrue(taps.pending(BINDING, NOW).isEmpty());
		taps.activate("latest", "new-binding", NOW);
		assertTrue(taps.pending("new-binding", NOW).isEmpty());
		assertTrue(taps.issue(target("stale"), NOW));
		taps.activate("stale", BINDING, NOW + FairvoiceNotificationTaps.LIFETIME_MS);
		assertTrue(taps.pending(BINDING, NOW + FairvoiceNotificationTaps.LIFETIME_MS).isEmpty());
	}

	private static FairvoiceNotificationTaps journal() {
		return new FairvoiceNotificationTaps(RuntimeEnvironment.getApplication(), STORE);
	}

	private static JSONObject target(String id) throws JSONException {
		return new JSONObject().put("recipient_binding", BINDING).put("delivery_id", id)
			.put("sender_account_id", "org.couchdb.user:clinic:alice");
	}
}
