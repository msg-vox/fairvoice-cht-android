package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Deduplicates incoming alerts and retains foreground receipts until the WebApp acknowledges them. */
final class FairvoiceMessageJournal {
	private static final long ALERT_LIFETIME_MS = 5 * 60 * 1000L;
	private static final int MAX_RECEIPTS = 512;
	private static final String MESSAGE_ID = "message_id";
	private static final String BINDING = "recipient_binding";
	private static final String SENDER_NAME = "sender_display_name";
	private static final String SENDER_ACCOUNT = "sender_account_id";
	private static final String ACCOUNT_PREFIX = "org.couchdb.user:";
	private static final String DELIVERY_ID = "delivery_id";
	private static final String SEEN_UNTIL = "seen_until";
	private static final String EXPIRES = "expires";
	private static final String DETAIL = "detail";
	private static final String[] DATA_FIELDS = { "version", "event", MESSAGE_ID, SENDER_ACCOUNT, SENDER_NAME, BINDING };

	private final SharedPreferences store;

	FairvoiceMessageJournal(Context context, String preferencesName) {
		store = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE);
	}

	JSONObject record(Map<String, String> data, String binding, long sentAt, int ttl, long now, boolean foreground) {
		if (!validPayload(data, binding) || sentAt <= 0 || ttl <= 0 || sentAt > now + ALERT_LIFETIME_MS) { return null; }
		long expires = Math.min(now + ALERT_LIFETIME_MS, sentAt + ttl * 1000L);
		if (now >= expires) { return null; }

		List<JSONObject> entries = currentEntries(binding, now);
		String messageId = data.get(MESSAGE_ID);
		if (entries.size() >= MAX_RECEIPTS || store.contains(messageId)) { return null; }
		try {
			JSONObject detail = new JSONObject();
			for (String field : DATA_FIELDS) {
				detail.put(field, data.get(field));
			}
			detail.put(DELIVERY_ID, UUID.randomUUID().toString());
			JSONObject entry = new JSONObject().put(MESSAGE_ID, messageId).put(BINDING, binding)
				.put(SEEN_UNTIL, now + ALERT_LIFETIME_MS).put(EXPIRES, expires);
			if (foreground) { entry.put(DETAIL, detail); }
			return store.edit().putString(messageId, entry.toString()).commit() ? detail : null;
		} catch (JSONException exception) {
			throw new IllegalStateException(exception);
		}
	}

	List<JSONObject> pending(String binding, long now) {
		List<JSONObject> details = new ArrayList<>();
		for (JSONObject entry : currentEntries(binding, now)) {
			JSONObject detail = entry.optJSONObject(DETAIL);
			if (detail != null) { details.add(detail); }
		}
		return details;
	}

	boolean acknowledge(String binding, String deliveryId, String status, long now) {
		if (!"handled".equals(status) && !"discarded".equals(status)) { return false; }
		for (JSONObject entry : currentEntries(binding, now)) {
			JSONObject detail = entry.optJSONObject(DETAIL);
			if (detail != null && deliveryId.equals(detail.optString(DELIVERY_ID))) {
				entry.remove(DETAIL);
				store.edit().putString(entry.optString(MESSAGE_ID), entry.toString()).apply();
				return true;
			}
		}
		return false;
	}

	void clear() {
		store.edit().clear().apply();
	}

	private List<JSONObject> currentEntries(String binding, long now) {
		List<JSONObject> entries = new ArrayList<>();
		SharedPreferences.Editor cleanup = store.edit();
		for (Map.Entry<String, ?> stored : store.getAll().entrySet()) {
			JSONObject entry = parse(stored.getValue());
			if (entry == null || now >= entry.optLong(SEEN_UNTIL) || !binding.equals(entry.optString(BINDING))) {
				cleanup.remove(stored.getKey());
				continue;
			}
			if (now >= entry.optLong(EXPIRES) && entry.remove(DETAIL) != null) {
				cleanup.putString(stored.getKey(), entry.toString());
			}
			entries.add(entry);
		}
		cleanup.apply();
		return entries;
	}

	private static JSONObject parse(Object value) {
		if (value instanceof String string) {
			try {
				return new JSONObject(string);
			} catch (JSONException ignored) {
				return null;
			}
		}
		return null;
	}

	private static boolean validPayload(Map<String, String> data, String binding) {
		if (binding.isEmpty() || !binding.equals(data.get(BINDING))
			|| !"1".equals(data.get("version")) || !"data_message".equals(data.get("event"))) {
			return false;
		}
		String id = Objects.toString(data.get(MESSAGE_ID), "");
		String sender = Objects.toString(data.get(SENDER_ACCOUNT), "");
		String name = Objects.toString(data.get(SENDER_NAME), "");
		return id.matches("data-message:(?:[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}" +
			"|00000000-0000-0000-0000-000000000000|ffffffff-ffff-ffff-ffff-ffffffffffff)")
			&& sender.startsWith(ACCOUNT_PREFIX) && !sender.substring(ACCOUNT_PREFIX.length()).trim().isEmpty()
			&& !name.trim().isEmpty();
	}
}
