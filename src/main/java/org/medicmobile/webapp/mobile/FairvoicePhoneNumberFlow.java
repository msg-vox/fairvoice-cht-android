package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentSender;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.Button;
import android.webkit.WebView;

import com.google.android.gms.auth.api.identity.GetPhoneNumberHintIntentRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.SignInClient;
import com.google.android.gms.common.api.ApiException;

import java.util.Locale;

/** Editable phone entry with an optional, non-submitting device-number suggestion. */
final class FairvoicePhoneNumberFlow implements FairvoiceLoginCoordinator.PhoneFormListener {
	static final int REQUEST_CODE = 106;
	private final Activity activity;
	private final FairvoiceLoginCoordinator coordinator;
	private final SignInClient signInClient;
	private final FairvoiceCountryPicker countryPicker;
	private WebView view;
	private long navigation;
	private long attempt;
	private final EditText input;
	private final Button countryButton;
	private final View send;
	private String selectedRegion;
	private boolean hintPending;
	private boolean pickerLaunched;

	FairvoicePhoneNumberFlow(Activity activity, FairvoiceLoginCoordinator coordinator) {
		this(activity, coordinator, Identity.getSignInClient(activity));
	}

	FairvoicePhoneNumberFlow(Activity activity, FairvoiceLoginCoordinator coordinator, SignInClient signInClient) {
		this.activity = activity;
		this.coordinator = coordinator;
		this.signInClient = signInClient;
		this.countryPicker = new FairvoiceCountryPicker(activity);
		input = activity.findViewById(R.id.fairvoicePhoneNumber);
		countryButton = activity.findViewById(R.id.fairvoicePhoneCountry);
		send = activity.findViewById(R.id.fairvoiceLoginAutomatic);
		selectedRegion = FairvoicePhoneNumbers.suggestedRegion(activity);
		if (input == null) { return; }
		countryButton.setText(countryLabel(selectedRegion));
		countryButton.setOnClickListener(ignored -> countryPicker.show(region -> {
			selectedRegion = region;
			countryButton.setText(countryLabel(region));
		}));
		input.addTextChangedListener(new TextWatcher() {
			@Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
			@Override public void onTextChanged(CharSequence text, int start, int before, int count) {
				input.setError(null);
				String normalized = text.toString().trim().startsWith("+")
					? FairvoicePhoneNumbers.normalize(text.toString(), null) : null;
				String region = FairvoicePhoneNumbers.regionOfInternationalNumber(normalized);
				if (region != null) { updateCountry(region); }
			}
			@Override public void afterTextChanged(Editable text) { }
		});
		send.setEnabled(false);
		send.setOnClickListener(ignored -> submit());
		activity.findViewById(R.id.fairvoicePhoneSuggestion).setOnClickListener(ignored -> requestHint());
	}

	@Override public void onPhoneFormReady(WebView webView, long navigationId, long attemptId) {
		view = webView;
		navigation = navigationId;
		attempt = attemptId;
		send.setEnabled(true);
	}

	void requestHint() {
		if (!current() || hintPending || pickerLaunched) { return; }
		long navigationId = navigation;
		long attemptId = attempt;
		hintPending = true;
		try {
			signInClient.getPhoneNumberHintIntent(GetPhoneNumberHintIntentRequest.builder().build())
				.addOnSuccessListener(activity, intent -> {
					if (!current(navigationId, attemptId)) { return; }
					try {
						activity.startIntentSenderForResult(intent.getIntentSender(), REQUEST_CODE,
							null, 0, 0, 0);
						pickerLaunched = true;
					} catch (IntentSender.SendIntentException | RuntimeException exception) {
						fillEntry(null, R.string.fairvoice_phone_unavailable);
					}
				})
				.addOnFailureListener(activity, error -> {
					if (current(navigationId, attemptId)) {
						fillEntry(null, R.string.fairvoice_phone_unavailable);
					}
				});
		} catch (RuntimeException | LinkageError error) {
			if (current()) { fillEntry(null, R.string.fairvoice_phone_unavailable); }
		}
	}

	void onHintResult(int resultCode, Intent data) {
		pickerLaunched = false;
		if (!hintPending || !current()) { return; }
		if (resultCode != Activity.RESULT_OK || data == null) {
			fillEntry(null, R.string.fairvoice_phone_no_result);
			return;
		}
		try {
			String number = signInClient.getPhoneNumberFromIntent(data);
			String region = FairvoicePhoneNumbers.regionOfInternationalNumber(number);
			if (FairvoicePhoneNumbers.normalize(number,
				region == null ? FairvoicePhoneNumbers.suggestedRegion(activity) : region) == null) {
				fillEntry(number, R.string.fairvoice_phone_invalid_hint);
			} else {
				fillEntry(number, R.string.fairvoice_phone_confirm);
			}
		} catch (ApiException | RuntimeException exception) {
			fillEntry(null, R.string.fairvoice_phone_no_result);
		}
	}

	private boolean current() {
		return view != null && coordinator.isPreAuthCurrent(navigation, attempt);
	}

	private boolean current(long navigationId, long attemptId) {
		return hintPending && navigation == navigationId && attempt == attemptId && current();
	}

	private void fillEntry(String proposed, int message) {
		if (!current() || input == null) { return; }
		hintPending = false;
		if (proposed != null) {
			String inferred = FairvoicePhoneNumbers.regionOfInternationalNumber(proposed);
			if (inferred != null) { selectedRegion = inferred; }
			countryButton.setText(countryLabel(selectedRegion));
			input.setText(proposed);
			input.setSelection(input.length());
		}
		input.setError(message == R.string.fairvoice_phone_confirm ? null : activity.getString(message));
	}

	private void submit() {
		if (!current() || input == null) { return; }
		String number = FairvoicePhoneNumbers.normalize(input.getText().toString(), selectedRegion);
		if (number == null) {
			input.setError(activity.getString(R.string.fairvoice_phone_error));
			input.requestFocus();
			return;
		}
		String actualRegion = FairvoicePhoneNumbers.regionOfInternationalNumber(number);
		if (actualRegion != null) { updateCountry(actualRegion); }
		if (!coordinator.confirmNumber(view, number)) {
			input.setError(activity.getString(R.string.fairvoice_phone_unsupported));
		}
	}

	private void updateCountry(String region) {
		selectedRegion = region;
		countryButton.setText(countryLabel(region));
	}

	private String countryLabel(String region) {
		return region == null ? activity.getString(R.string.fairvoice_country_choose)
			: FairvoiceCountryPicker.label(region, Locale.getDefault());
	}

	@Override public void onPhoneFormLeft() {
		view = null;
		hintPending = false;
		send.setEnabled(false);
		countryPicker.dismiss();
	}
}
