package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.google.android.gms.auth.api.phone.SmsRetriever;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Status;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Receives one Fairvoice login SMS during the active phone request. */
final class FairvoiceSmsRetriever {
	interface StartCallback { void onReady(); }

	private static final String LOG_TAG = "FairvoiceSmsRetriever";
	private static final long WINDOW_MS = 5 * 60 * 1000L;
	// Sender contract: "Fairvoice login code: 123456\n<11-character app hash>".
	private static final Pattern MESSAGE = Pattern.compile(
		"\\AFairvoice login code: ([0-9]{6})\\r?\\n[A-Za-z0-9+/]{11}\\z");
	private final Activity activity;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final FairvoiceLoginCoordinator coordinator;
	private BroadcastReceiver receiver;
	private Runnable timeout;
	private long attempt;
	private long generation;
	private String code;
	private String expectedHash;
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
		try { expectedHash = FairvoiceSmsHash.installed(activity); }
		catch (Exception | LinkageError error) { expectedHash = null; }
		if (expectedHash == null) { manualFallback(); return; }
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
					String parsed = parse(message, expectedHash);
					Log.i(LOG_TAG, "SMS received; format=" + (parsed == null ? "rejected" : "accepted"));
					if (parsed == null) { manualFallback(); return; }
					code = parsed;
					pending = false;
					expectedHash = null;
					if (timeout != null) { handler.removeCallbacks(timeout); timeout = null; }
					unregister();
					coordinator.onCodeAvailable(coordinator.getNavigationId(), attemptId);
				}
			}
		};
		try {
			IntentFilter filter = new IntentFilter(SmsRetriever.SMS_RETRIEVED_ACTION);
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
				activity.registerReceiver(receiver, filter, SmsRetriever.SEND_PERMISSION, handler,
					Context.RECEIVER_EXPORTED);
			} else {
				activity.registerReceiver(receiver, filter, SmsRetriever.SEND_PERMISSION, handler);
			}
			timeout = () -> {
				if (pending && generation == activeGeneration && attempt == attemptId) { manualFallback(); }
			};
			handler.postDelayed(timeout, WINDOW_MS);
			SmsRetriever.getClient(activity).startSmsRetriever()
				.addOnCompleteListener(activity, task -> {
					if (generation != activeGeneration || attempt != attemptId || !pending) { return; }
					if (!task.isSuccessful()) { manualFallback(); }
					else { deliverReady(); }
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
		expectedHash = null;
		readyCallback = null;
		if (timeout != null) { handler.removeCallbacks(timeout); timeout = null; }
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
		Toast.makeText(activity, R.string.fairvoice_sms_manual, Toast.LENGTH_LONG).show();
		if (callback != null) { callback.onReady(); }
	}

	private void deliverReady() {
		StartCallback callback = readyCallback;
		readyCallback = null;
		if (callback != null) { callback.onReady(); }
	}

	static String parse(String message, String expectedHash) {
		if (message == null || message.getBytes(StandardCharsets.UTF_8).length > 140) { return null; }
		Matcher match = MESSAGE.matcher(message);
		return match.matches() && expectedHash != null && message.endsWith(expectedHash)
			? match.group(1) : null;
	}
}
