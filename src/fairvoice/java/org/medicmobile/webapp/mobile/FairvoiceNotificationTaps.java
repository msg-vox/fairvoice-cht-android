package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Stores issued notification targets and explicit taps independently of the short-lived receipt journal. */
final class FairvoiceNotificationTaps {
	static final long LIFETIME_MS = 24 * 60 * 60 * 1000L;
	private static final int MAX_TARGETS = 512;
	private static final String DETAIL = "detail";
	private static final String EXPIRES = "expires";
	private static final String PENDING = "pending";

	private final SharedPreferences store;

	FairvoiceNotificationTaps(Context context, String name) {
		store = context.getSharedPreferences(name, Context.MODE_PRIVATE);
	}

	boolean issue(JSONObject detail, long now) {
		SharedPreferences.Editor changes = store.edit();
		int retained = 0;
		for (JSONObject existing : entries(detail.optString("recipient_binding"), now)) {
			JSONObject target = existing.optJSONObject(DETAIL);
			if (!existing.optBoolean(PENDING) && detail.optString("sender_account_id")
				.equals(target.optString("sender_account_id"))) {
				changes.remove(target.optString("delivery_id"));
			} else {
				retained++;
			}
		}
		if (retained >= MAX_TARGETS) { return false; }
		try {
			JSONObject entry = new JSONObject().put(DETAIL, detail).put(EXPIRES, now + LIFETIME_MS);
			return changes.putString(detail.optString("delivery_id"), entry.toString()).commit();
		} catch (JSONException exception) {
			throw new IllegalStateException(exception);
		}
	}

	boolean activate(String id, String binding, long now) {
		JSONObject entry = read(id, binding, now);
		if (entry == null || entry.optBoolean(PENDING)) { return false; }
		try {
			return store.edit().putString(id, entry.put(PENDING, true).toString()).commit();
		} catch (JSONException exception) {
			throw new IllegalStateException(exception);
		}
	}

	List<JSONObject> pending(String binding, long now) {
		List<JSONObject> details = new ArrayList<>();
		for (JSONObject entry : entries(binding, now)) {
			if (entry.optBoolean(PENDING)) { details.add(entry.optJSONObject(DETAIL)); }
		}
		return details;
	}

	boolean acknowledge(String id, String binding, long now) {
		JSONObject entry = read(id, binding, now);
		return entry != null && entry.optBoolean(PENDING) && store.edit().remove(id).commit();
	}

	void clear() {
		store.edit().clear().apply();
	}

	private List<JSONObject> entries(String binding, long now) {
		List<JSONObject> entries = new ArrayList<>();
		for (String id : store.getAll().keySet()) {
			JSONObject entry = read(id, binding, now);
			if (entry != null) { entries.add(entry); }
		}
		return entries;
	}

	private JSONObject read(String id, String binding, long now) {
		String value = store.getString(id, null);
		if (value == null) { return null; }
		try {
			JSONObject entry = new JSONObject(value);
			JSONObject detail = entry.optJSONObject(DETAIL);
			if (detail != null && now < entry.optLong(EXPIRES) && binding.equals(detail.optString("recipient_binding"))) {
				return entry;
			}
		} catch (JSONException ignored) {
			// Drop an unreadable entry.
		}
		store.edit().remove(id).apply();
		return null;
	}
}
