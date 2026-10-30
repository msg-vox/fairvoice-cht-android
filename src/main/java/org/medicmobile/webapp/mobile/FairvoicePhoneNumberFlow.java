package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.webkit.WebView;

import com.google.android.gms.auth.api.identity.GetPhoneNumberHintIntentRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.SignInClient;
import com.google.android.gms.common.api.ApiException;

import java.util.Locale;

/** Phone Number Hint and an editable confirmation for the active Fairvoice phone form. */
final class FairvoicePhoneNumberFlow implements FairvoiceLoginCoordinator.PhoneFormListener {
	static final int REQUEST_CODE = 106;
	private final Activity activity;
	private final FairvoiceLoginCoordinator coordinator;
	private final SignInClient signInClient;
	private final FairvoiceCountryPicker countryPicker;
	private WebView view;
	private long navigation;
	private long attempt;
	private AlertDialog dialog;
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
	}

	@Override public void onPhoneFormReady(WebView webView, long navigationId, long attemptId) {
		view = webView;
		navigation = navigationId;
		attempt = attemptId;
		hintPending = true;
		if (pickerLaunched) {
			showEntry(null, R.string.fairvoice_phone_unavailable);
			return;
		}
		try {
			signInClient.getPhoneNumberHintIntent(GetPhoneNumberHintIntentRequest.builder().build())
				.addOnSuccessListener(activity, intent -> {
					if (!current(navigationId, attemptId)) { return; }
					try {
						activity.startIntentSenderForResult(intent.getIntentSender(), REQUEST_CODE,
							null, 0, 0, 0);
						pickerLaunched = true;
					} catch (IntentSender.SendIntentException | RuntimeException exception) {
						showEntry(null, R.string.fairvoice_phone_unavailable);
					}
				})
				.addOnFailureListener(activity, error -> {
					if (current(navigationId, attemptId)) {
						showEntry(null, R.string.fairvoice_phone_unavailable);
					}
				});
		} catch (RuntimeException | LinkageError error) {
			if (current()) { showEntry(null, R.string.fairvoice_phone_unavailable); }
		}
	}

	void onHintResult(int resultCode, Intent data) {
		pickerLaunched = false;
		if (!hintPending || !current()) { return; }
		if (resultCode != Activity.RESULT_OK || data == null) {
			showEntry(null, R.string.fairvoice_phone_no_result);
			return;
		}
		try {
			String number = signInClient.getPhoneNumberFromIntent(data);
			String region = FairvoicePhoneNumbers.regionOfInternationalNumber(number);
			if (FairvoicePhoneNumbers.normalize(number,
				region == null ? FairvoicePhoneNumbers.suggestedRegion(activity) : region) == null) {
				showEntry(number, R.string.fairvoice_phone_invalid_hint);
			} else {
				showEntry(number, R.string.fairvoice_phone_confirm);
			}
		} catch (ApiException | RuntimeException exception) {
			showEntry(null, R.string.fairvoice_phone_no_result);
		}
	}

	private boolean current() {
		return view != null && coordinator.isPreAuthCurrent(navigation, attempt);
	}

	private boolean current(long navigationId, long attemptId) {
		return hintPending && navigation == navigationId && attempt == attemptId && current();
	}

	private void showEntry(String proposed, int message) {
		if (!current()) { return; }
		hintPending = false;
		LinearLayout content = new LinearLayout(activity);
		content.setOrientation(LinearLayout.VERTICAL);
		int padding = (int) (24 * activity.getResources().getDisplayMetrics().density);
		content.setPadding(padding, padding / 2, padding, 0);
		TextView explanation = new TextView(activity);
		explanation.setText(message);
		content.addView(explanation);
		String inferredRegion = FairvoicePhoneNumbers.regionOfInternationalNumber(proposed);
		String[] selectedRegion = { inferredRegion == null
			? FairvoicePhoneNumbers.suggestedRegion(activity) : inferredRegion };
		TextView countryLabel = new TextView(activity);
		countryLabel.setText(R.string.fairvoice_country_label);
		LinearLayout.LayoutParams countryLabelLayout = new LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		countryLabelLayout.topMargin = padding / 2;
		content.addView(countryLabel, countryLabelLayout);
		Button countryButton = new Button(activity);
		countryButton.setAllCaps(false);
		countryButton.setText(countryLabel(selectedRegion[0]));
		countryButton.setOnClickListener(ignored -> countryPicker.show(region -> {
			if (!current()) { return; }
			selectedRegion[0] = region;
			countryButton.setText(countryLabel(region));
		}));
		content.addView(countryButton);
		TextView label = new TextView(activity);
		label.setText(R.string.fairvoice_phone_label);
		LinearLayout.LayoutParams labelLayout = new LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		labelLayout.topMargin = padding / 2;
		content.addView(label, labelLayout);
		EditText input = new EditText(activity);
		input.setSingleLine(true);
		input.setInputType(InputType.TYPE_CLASS_PHONE);
		input.setHint(R.string.fairvoice_phone_hint);
		input.setContentDescription(activity.getString(R.string.fairvoice_phone_label));
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			input.setAutofillHints(View.AUTOFILL_HINT_PHONE);
		}
		if (proposed != null) { input.setText(proposed); input.setSelection(input.length()); }
		content.addView(input);
		TextView help = new TextView(activity);
		help.setText(R.string.fairvoice_phone_help);
		content.addView(help);
		Button reset = new Button(activity, null, 0, R.style.FairvoiceLoginResetButton);
		reset.setText(R.string.fairvoice_login_reset);
		reset.setTextSize(14);
		reset.setAllCaps(false);
		LinearLayout.LayoutParams resetLayout = new LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		resetLayout.gravity = Gravity.END;
		content.addView(reset, resetLayout);
		reset.setOnClickListener(ignored -> coordinator.resetLogin(view));
		dialog = new AlertDialog.Builder(activity)
			.setTitle(proposed == null ? R.string.fairvoice_phone_enter_title : R.string.fairvoice_phone_confirm_title)
			.setView(content)
			.setPositiveButton(R.string.fairvoice_phone_send, null)
			.setNegativeButton(R.string.fairvoice_phone_web_form, (ignored, which) -> coordinator.chooseManualLogin())
			.create();
		dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
			if (!current()) { dismiss(); return; }
			String number = FairvoicePhoneNumbers.normalize(input.getText().toString(), selectedRegion[0]);
			if (number == null) {
				input.setError(activity.getString(R.string.fairvoice_phone_error));
				input.requestFocus();
				return;
			}
			String actualRegion = FairvoicePhoneNumbers.regionOfInternationalNumber(number);
			if (actualRegion != null && !actualRegion.equals(selectedRegion[0])) {
				selectedRegion[0] = actualRegion;
				countryButton.setText(countryLabel(actualRegion));
				input.setText(number);
				input.setError(activity.getString(R.string.fairvoice_phone_country_changed));
				return;
			}
			if (coordinator.confirmNumber(view, number)) { dismiss(); }
			else { input.setError(activity.getString(R.string.fairvoice_phone_unsupported)); }

		}));
		dialog.setOnCancelListener(ignored -> coordinator.chooseManualLogin());
		dialog.show();
	}

	private String countryLabel(String region) {
		return region == null ? activity.getString(R.string.fairvoice_country_choose)
			: FairvoiceCountryPicker.label(region, Locale.getDefault());
	}

	@Override public void onPhoneFormLeft() {
		view = null;
		hintPending = false;
		countryPicker.dismiss();
		dismiss();
	}

	private void dismiss() {
		if (dialog != null) {
			AlertDialog old = dialog;
			dialog = null;
			old.dismiss();
		}
	}
}
