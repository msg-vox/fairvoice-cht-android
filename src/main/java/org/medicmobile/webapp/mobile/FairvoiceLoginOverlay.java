package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.TextView;

/** Covers automated login steps while keeping interactive forms accessible. */
final class FairvoiceLoginOverlay implements FairvoiceLoginCoordinator.PresentationListener {
	private final Activity activity;
	private final WebView webView;
	private final View overlay;
	private final View reset;
	private final TextView status;
	private final FairvoiceLoginCoordinator coordinator;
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
		activity.findViewById(R.id.fairvoiceLoginChoiceManual).setOnClickListener(ignored -> coordinator.chooseManualLogin());
		activity.findViewById(R.id.fairvoiceLoginManual).setOnClickListener(ignored -> continueManually());
		wirePrivacyPolicy(activity, overlay);
		coordinator.setPresentationListener(this);
	}

	/** Show the same entry layout before a validated routing snapshot can initialize the browser. */
	static boolean showRoutingReadiness(Activity activity, boolean failed, Runnable retry) {
		View entry = activity.getLayoutInflater().inflate(R.layout.fairvoice_login_overlay,
			activity.findViewById(android.R.id.content), false);
		View number = entry.findViewById(R.id.fairvoicePhoneNumber);
		if (number == null) { return false; }
		entry.setVisibility(View.VISIBLE);
		entry.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.VISIBLE);
		for (int id : new int[] { R.id.fairvoicePhoneNumber, R.id.fairvoicePhoneCountry,
			R.id.fairvoicePhoneSuggestion, R.id.fairvoiceLoginAutomatic, R.id.fairvoiceLoginChoiceManual }) {
			entry.findViewById(id).setEnabled(false);
		}
		String region = FairvoicePhoneNumbers.suggestedRegion(activity);
		((TextView) entry.findViewById(R.id.fairvoicePhoneCountry)).setText(region == null
			? activity.getString(R.string.fairvoice_country_choose)
			: FairvoiceCountryPicker.label(region, java.util.Locale.getDefault()));
		((TextView) entry.findViewById(R.id.fairvoiceLoginStatus)).setText(failed
			? R.string.login_routing_unavailable : R.string.login_routing_loading);
		entry.findViewById(R.id.fairvoiceLoginProgress).setVisibility(failed ? View.GONE : View.VISIBLE);
		TextView retryButton = entry.findViewById(R.id.fairvoiceLoginManual);
		retryButton.setText(R.string.login_routing_retry);
		retryButton.setVisibility(failed ? View.VISIBLE : View.GONE);
		retryButton.setOnClickListener(ignored -> retry.run());
		wirePrivacyPolicy(activity, entry);
		activity.setContentView(entry);
		return true;
	}

	private static void wirePrivacyPolicy(Activity activity, View root) {
		View policy = root.findViewById(R.id.fairvoiceLoginPrivacyPolicy);
		if (policy != null) {
			policy.setOnClickListener(view -> activity.startActivity(
				new Intent(Intent.ACTION_VIEW, Uri.parse(view.getTag().toString()))));
		}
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
				activity.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.VISIBLE);
				setPhoneFormVisible(true);
				activity.findViewById(R.id.fairvoiceLoginAutomatic).setEnabled(false);
				activity.findViewById(R.id.fairvoiceLoginChoiceManual).setEnabled(false);
				View retry = activity.findViewById(R.id.fairvoiceLoginManual);
				retry.setVisibility(presentation == FairvoiceLoginCoordinator.Presentation.ROUTING_ERROR ? View.VISIBLE : View.GONE);
				((TextView) retry).setText(R.string.login_routing_retry);
				retry.setOnClickListener(ignored -> coordinator.retryPreparation());
				break;
			case ERROR:
				show(R.string.fairvoice_login_unavailable);
				activity.findViewById(R.id.fairvoiceLoginProgress).setVisibility(View.GONE);
				activity.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.VISIBLE);
				setPhoneFormVisible(false);
				activity.findViewById(R.id.fairvoiceLoginChoiceManual).setEnabled(true);
				TextView retryLogin = activity.findViewById(R.id.fairvoiceLoginManual);
				retryLogin.setText(R.string.login_routing_retry);
				retryLogin.setOnClickListener(ignored -> coordinator.retryLogin());
				break;
			case NUMBER_ENTRY:
			case CHOICE:
				show(R.string.fairvoice_login_choice);
				setPhoneFormVisible(true);
				activity.findViewById(R.id.fairvoiceLoginAutomatic).setEnabled(true);
				activity.findViewById(R.id.fairvoiceLoginChoiceManual).setEnabled(true);
				activity.findViewById(R.id.fairvoiceLoginProgress).setVisibility(View.GONE);
				activity.findViewById(R.id.fairvoiceLoginManual).setVisibility(View.GONE);
				activity.findViewById(R.id.fairvoiceLoginChoices).setVisibility(View.VISIBLE);
				View suggestion = activity.findViewById(R.id.fairvoicePhoneSuggestion);
				if (suggestion != null) { suggestion.requestFocus(); }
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

	private void setPhoneFormVisible(boolean visible) {
		View form = activity.findViewById(R.id.fairvoiceLoginPhoneForm);
		if (form == null) { form = activity.findViewById(R.id.fairvoiceLoginAutomatic); }
		form.setVisibility(visible ? View.VISIBLE : View.GONE);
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
