package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

/** Covers automated login steps while keeping interactive forms accessible. */
final class FairvoiceLoginOverlay implements FairvoiceLoginCoordinator.PresentationListener {
	private static final long TIMEOUT_MS = 30_000;
	private final Activity activity;
	private final WebView webView;
	private final View overlay;
	private final View reset;
	private final TextView status;
	private final FairvoiceLoginCoordinator coordinator;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Runnable timeout;
	private boolean timeoutPending;
	private boolean destroyed;
	private long revision;
	private int previousAccessibility;

	FairvoiceLoginOverlay(Activity activity, WebView webView, FairvoiceLoginCoordinator coordinator) {
		this.activity = activity;
		this.webView = webView;
		this.coordinator = coordinator;
		overlay = activity.findViewById(R.id.fairvoiceLoginOverlay);
		reset = activity.findViewById(R.id.fairvoiceLoginReset);
		reset.setOnClickListener(ignored -> coordinator.resetLogin(webView));
		status = activity.findViewById(R.id.fairvoiceLoginStatus);
		activity.findViewById(R.id.fairvoiceLoginAutomatic).setOnClickListener(ignored -> coordinator.startAutomaticLogin(webView));
		activity.findViewById(R.id.fairvoiceLoginChoiceManual).setOnClickListener(ignored -> coordinator.chooseManualLogin());
		activity.findViewById(R.id.fairvoiceLoginManual).setOnClickListener(ignored -> continueManually());
		View privacyPolicy = activity.findViewById(R.id.fairvoiceLoginPrivacyPolicy);
		if (privacyPolicy != null) {
			privacyPolicy.setOnClickListener(view -> activity.startActivity(
				new Intent(Intent.ACTION_VIEW, Uri.parse(view.getTag().toString()))));
		}
		timeout = () -> {
			if (destroyed || !isVisible()) { return; }
			continueManually();
			Toast.makeText(activity, R.string.fairvoice_login_timeout, Toast.LENGTH_LONG).show();
		};
		coordinator.setPresentationListener(this);
	}

	@Override public void onPresentationChanged(FairvoiceLoginCoordinator.Presentation presentation,
		long navigation, long attempt) {
		if (destroyed || navigation != coordinator.getNavigationId() || attempt != coordinator.getAttemptId()) { return; }
		reset.setVisibility(coordinator.isResetAvailable() ? View.VISIBLE : View.GONE);
		long currentRevision = ++revision;
		switch (presentation) {
			case ROUTING_LOADING:
			case ROUTING_ERROR:
				show(presentation == FairvoiceLoginCoordinator.Presentation.ROUTING_ERROR
					? R.string.login_routing_unavailable : R.string.login_routing_loading);
				handler.removeCallbacks(timeout);
				timeoutPending = false;
				View retry = activity.findViewById(R.id.fairvoiceLoginManual);
				retry.setVisibility(presentation == FairvoiceLoginCoordinator.Presentation.ROUTING_ERROR ? View.VISIBLE : View.GONE);
				((TextView) retry).setText(R.string.login_routing_retry);
				retry.setOnClickListener(ignored -> coordinator.retryPreparation());
				break;
			case ERROR:
				Toast.makeText(activity, R.string.fairvoice_login_unavailable, Toast.LENGTH_LONG).show();
				hide();
				break;
			case CHOICE:
				show(R.string.fairvoice_login_choice);
				handler.removeCallbacks(timeout);
				timeoutPending = false;
				activity.findViewById(R.id.fairvoiceLoginProgress).setVisibility(View.GONE);
				activity.findViewById(R.id.fairvoiceLoginManual).setVisibility(View.GONE);
				activity.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.VISIBLE);
				activity.findViewById(R.id.fairvoiceLoginAutomatic).requestFocus();
				break;
			case PREPARING:
				show(R.string.fairvoice_login_preparing);
				break;
			case REQUESTING_CODE:
				show(R.string.fairvoice_login_requesting_code);
				break;
			case SIGNING_IN:
				show(R.string.fairvoice_login_signing_in);
				break;
			case PHONE_READY:
			case CODE_READY:
			case COMPLETE:
				revealWhenRendered(currentRevision, navigation, attempt);
				break;
			default:
				hide();
				break;
		}
	}

	private void show(int message) {
		((TextView) activity.findViewById(R.id.fairvoiceLoginManual)).setText(R.string.fairvoice_login_manual);
		activity.findViewById(R.id.fairvoiceLoginManual).setOnClickListener(ignored -> continueManually());
		activity.findViewById(R.id.fairvoiceLoginProgress).setVisibility(View.VISIBLE);
		activity.findViewById(R.id.fairvoiceLoginManual).setVisibility(View.VISIBLE);
		activity.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.GONE);
		if (!isVisible()) {
			previousAccessibility = webView.getImportantForAccessibility();
			webView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
			overlay.setVisibility(View.VISIBLE);
			View focus = activity.getCurrentFocus();
			InputMethodManager keyboard = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
			if (keyboard != null && focus != null) { keyboard.hideSoftInputFromWindow(focus.getWindowToken(), 0); }
			overlay.requestFocus();
		}
		if (!activity.getString(message).contentEquals(status.getText())) { status.setText(message); }
		// Redirects and duplicate ready callbacks must not extend a stalled operation.
		if (!timeoutPending) {
			timeoutPending = true;
			handler.postDelayed(timeout, TIMEOUT_MS);
		}
	}

	private void revealWhenRendered(long currentRevision, long navigation, long attempt) {
		if (!isVisible()) { return; }
		Runnable reveal = () -> {
			if (!destroyed && revision == currentRevision && navigation == coordinator.getNavigationId()
				&& attempt == coordinator.getAttemptId()) { hide(); }
		};
		webView.postVisualStateCallback(currentRevision, new WebView.VisualStateCallback() {
			@Override public void onComplete(long requestId) { reveal.run(); }
		});
	}

	private void hide() {
		handler.removeCallbacks(timeout);
		timeoutPending = false;
		if (isVisible()) {
			overlay.clearFocus();
			overlay.setVisibility(View.GONE);
			webView.setImportantForAccessibility(previousAccessibility);
		}
	}

	boolean isVisible() { return overlay.getVisibility() == View.VISIBLE; }

	void continueManually() {
		if (!destroyed) { coordinator.chooseManualLogin(); }
	}

	void destroy() {
		destroyed = true;
		revision++;
		coordinator.setPresentationListener(null);
		reset.setVisibility(View.GONE);
		hide();
	}
}
