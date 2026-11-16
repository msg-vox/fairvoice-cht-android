package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.log;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.android.gms.auth.api.phone.SmsRetriever;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Status;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Receives one Fairvoice login SMS during the active phone request. */
final class FairvoiceSmsRetriever {
	interface StartCallback { void onReady(); }

	private static final String LOG_TAG = "FairvoiceSmsRetriever";
	// Sender contract: "Fairvoice login code: 123456\n<11-character app hash>".
	private static final Pattern MESSAGE = Pattern.compile(
		"\\AFairvoice login code: ([0-9]{6})\\r?\\n[A-Za-z0-9+/]{11}\\z");
	private final Activity activity;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final FairvoiceLoginCoordinator coordinator;
	private BroadcastReceiver receiver;
	private long attempt;
	private long generation;
	private String code;
	private Set<String> expectedHashes;
	private boolean pending;
	private StartCallback readyCallback;

	FairvoiceSmsRetriever(Activity activity, FairvoiceLoginCoordinator coordinator) {
		this.activity = activity;
		this.coordinator = coordinator;
	}

	void start(long attemptId, StartCallback callback) {
		stop();
		attempt = attemptId;
		long activeGeneration = generation;
		pending = true;
		readyCallback = callback;
		try { expectedHashes = FairvoiceSmsHash.installed(activity); }
		catch (Exception | LinkageError error) { expectedHashes = null; }
		if (expectedHashes == null || expectedHashes.isEmpty()) { manualFallback(); return; }
		receiver = new BroadcastReceiver() {
			@Override public void onReceive(Context context, Intent intent) {
				if (!pending || generation != activeGeneration || attempt != attemptId
					|| !SmsRetriever.SMS_RETRIEVED_ACTION.equals(intent.getAction())) {
					return;
				}
				Bundle extras = intent.getExtras();
				if (extras == null) { return; }
				Status status = extras.getParcelable(SmsRetriever.EXTRA_STATUS);
				if (status == null) { return; }
				if (status.getStatusCode() == CommonStatusCodes.TIMEOUT) {
					manualFallback();
				} else if (status.getStatusCode() == CommonStatusCodes.SUCCESS) {
					String message = extras.getString(SmsRetriever.EXTRA_SMS_MESSAGE);
					String parsed = parse(message, expectedHashes);
					Log.i(LOG_TAG, "SMS received; format=" + (parsed == null ? "rejected" : "accepted"));
					if (parsed == null) { manualFallback(); return; }
					code = parsed;
					pending = false;
					expectedHashes = null;
					unregister();
					coordinator.onCodeAvailable(coordinator.getNavigationId(), attemptId);
				}
			}
		};
		try {
			IntentFilter filter = new IntentFilter(SmsRetriever.SMS_RETRIEVED_ACTION);
			ContextCompat.registerReceiver(activity, receiver, filter, SmsRetriever.SEND_PERMISSION, handler,
				ContextCompat.RECEIVER_EXPORTED);
			SmsRetriever.getClient(activity).startSmsRetriever()
				.addOnCompleteListener(activity, task -> {
					if (generation != activeGeneration || attempt != attemptId || !pending) { return; }
					if (!task.isSuccessful()) { manualFallback(); }
					else { coordinator.onSmsListening(attempt); deliverReady(); }
				});
		} catch (RuntimeException | LinkageError error) {
			manualFallback();
		}
	}

	String takeCode(long attemptId) {
		if (attempt != attemptId) { return null; }
		String result = code;
		code = null;
		return result;
	}

	boolean hasCode(long attemptId) { return attempt == attemptId && code != null; }

	void stop() {
		generation++;
		pending = false;
		code = null;
		expectedHashes = null;
		readyCallback = null;
		unregister();
	}

	private void unregister() {
		if (receiver != null) {
			try { activity.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) { /* not registered */ }
			receiver = null;
		}
	}

	private void manualFallback() {
		StartCallback callback = readyCallback;
		stop();
		coordinator.onSmsUnavailable(attempt, callback);
	}

	private void deliverReady() {
		StartCallback callback = readyCallback;
		readyCallback = null;
		if (callback != null) { callback.onReady(); }
	}

	static String parse(String message, Set<String> expectedHashes) {
		if (message == null) {
			log(FairvoiceSmsRetriever.class, "SMS diagnostic: expectedHashes=%s, messagePresent=false", expectedHashes);
			return null;
		}
		int bytes = message.getBytes(StandardCharsets.UTF_8).length;
		Matcher match = MESSAGE.matcher(message);
		boolean formatMatches = match.matches();
		boolean hashMatches = formatMatches && expectedHashes != null
			&& expectedHashes.contains(message.substring(message.length() - 11));
		boolean trailingWhitespace = !message.isEmpty()
			&& Character.isWhitespace(message.charAt(message.length() - 1));
		// Release diagnostic: never include the message or OTP in logs.
		log(FairvoiceSmsRetriever.class,
			"SMS diagnostic: expectedHashes=%s, formatMatches=%s, hashMatches=%s, bytes=%d, trailingWhitespace=%s",
			expectedHashes, formatMatches, hashMatches, bytes, trailingWhitespace);
		return bytes <= 140 && formatMatches && hashMatches
			? match.group(1) : null;
	}
}
