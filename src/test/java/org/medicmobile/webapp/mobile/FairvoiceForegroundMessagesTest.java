package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.HashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceForegroundMessagesTest {
	private static final String PREFS = "foreground-receipts-test";
	private static final String BINDING = "active-binding";
	private static final long NOW = 1_000_000;
	private static final int TTL = 60;

	private Context context;
	private FairvoiceForegroundMessages messages;
	private Map<String, String> payload;

	@Before
	public void setUp() {
		context = RuntimeEnvironment.getApplication();
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit();
		messages = new FairvoiceForegroundMessages(context, PREFS);
		payload = new HashMap<>(Map.of(
			"version", "1",
			"event", "data_message",
			"message_id", "data-message:550e8400-e29b-41d4-a716-446655440000",
			"recipient_binding", BINDING,
			"sender_account_id", "org.couchdb.user:clinic:alice",
			"sender_display_name", "Alice"
		));
	}

	@Test
	public void rejectsWrongBindingInvalidPayloadAndExpiredDelivery() {
		assertNull(messages.record(payload, "previous-binding", NOW, TTL, NOW));
		assertNull(messages.record(payload, BINDING, NOW, TTL, NOW + 60_000));
		assertNull(messages.record(payload, BINDING, NOW, 0, NOW));
		payload.put("version", "2");
		assertNull(messages.record(payload, BINDING, NOW, TTL, NOW));
		payload.put("version", "1");
		payload.put("message_id", "data-message:550e8400-E29B-41D4-A716-446655440000");
		assertNull(messages.record(payload, BINDING, NOW, TTL, NOW));
		assertTrue(messages.pending(BINDING, NOW).isEmpty());
	}

	@Test
	public void keepsOnePendingReceiptAndDeliveryIdAcrossRecreation() throws JSONException {
		payload.put("untrusted_extra", "ignore me");
		assertEquals("Alice", messages.record(payload, BINDING, NOW, TTL, NOW));
		JSONObject original = messages.pending(BINDING, NOW).get(0);
		assertEquals("org.couchdb.user:clinic:alice", original.getString("sender_account_id"));
		assertFalse(original.has("untrusted_extra"));

		FairvoiceForegroundMessages recreated = new FairvoiceForegroundMessages(context, PREFS);
		assertNull(recreated.record(payload, BINDING, NOW, TTL, NOW + 1));
		assertEquals(1, recreated.pending(BINDING, NOW + 1).size());
		assertEquals(original.getString("delivery_id"), recreated.pending(BINDING, NOW + 1).get(0).getString("delivery_id"));
	}

	@Test
	public void retainsRetryAndDeduplicatesAcknowledgedOrExpiredReceipts() throws JSONException {
		messages.record(payload, BINDING, NOW, TTL, NOW);
		String deliveryId = messages.pending(BINDING, NOW).get(0).getString("delivery_id");
		assertFalse(messages.acknowledge(BINDING, deliveryId, "retry", NOW));
		assertFalse(messages.acknowledge(BINDING, "another-delivery", "handled", NOW));
		assertEquals(1, messages.pending(BINDING, NOW).size());
		assertTrue(messages.acknowledge(BINDING, deliveryId, "handled", NOW));
		assertTrue(messages.pending(BINDING, NOW).isEmpty());
		assertNull(messages.record(payload, BINDING, NOW + 5_000, TTL, NOW + 5_000));
	}

	@Test
	public void dropsExpiredPendingReceiptsAndClearsTheSessionJournal() {
		messages.record(payload, BINDING, NOW, TTL, NOW);
		assertTrue(messages.pending(BINDING, NOW + 60_000).isEmpty());
		assertNull(messages.record(payload, BINDING, NOW + 60_000, TTL, NOW + 60_000));
		messages.clear();
		assertEquals("Alice", messages.record(payload, BINDING, NOW + 60_000, TTL, NOW + 60_000));
		assertTrue(messages.pending("new-binding", NOW + 60_000).isEmpty());
	}
}
