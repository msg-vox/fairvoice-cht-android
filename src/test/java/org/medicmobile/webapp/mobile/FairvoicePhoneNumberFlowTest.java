package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Looper;
import android.widget.EditText;
import android.webkit.WebView;

import com.google.android.gms.auth.api.identity.SignInClient;
import com.google.android.gms.tasks.TaskCompletionSource;
import com.google.android.gms.tasks.Tasks;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class FairvoicePhoneNumberFlowTest {
	private Activity activity;
	private WebView view;
	private FairvoiceLoginCoordinator coordinator;
	private FairvoicePhoneNumberFlow flow;
	private SignInClient client;
	private EditText number;

	@Before public void setup() throws Exception {
		activity = Robolectric.buildActivity(Activity.class).setup().get();
		activity.setContentView(R.layout.main);
		number = activity.findViewById(R.id.fairvoicePhoneNumber);
		org.junit.Assume.assumeNotNull(number); // The form belongs to Fairvoice's resources.
		view = mock(WebView.class);
		coordinator = new FairvoiceLoginCoordinator(LoginRoutingTest.settings());
		client = mock(SignInClient.class);
		when(client.getPhoneNumberHintIntent(any())).thenReturn(new TaskCompletionSource<PendingIntent>().getTask());
		flow = new FairvoicePhoneNumberFlow(activity, coordinator, client);
		coordinator.setPhoneFormListener(flow);
		new FairvoiceLoginOverlay(activity, view, coordinator);
		coordinator.initialize(view);
	}

	@After public void cleanup() {
		if (coordinator != null) { coordinator.destroy(); }
		activity.finish();
	}

	private void send() { activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick(); }

	private void hint(String proposed) throws Exception {
		flow.requestHint();
		Intent data = new Intent();
		when(client.getPhoneNumberFromIntent(data)).thenReturn(proposed);
		flow.onHintResult(Activity.RESULT_OK, data);
		shadowOf(Looper.getMainLooper()).idle();
	}

	@Test public void entryIsFirstAndDoesNotRequestSuggestionAutomatically() {
		assertTrue(activity.findViewById(R.id.fairvoiceLoginChoices).isShown());
		verify(client, never()).getPhoneNumberHintIntent(any());
		verify(view, never()).loadUrl(anyString());
		number.setText("+2250701234567");
		send();
		verify(view).loadUrl("https://cote.fairvoice.net/medic/login");
	}

	@Test public void suggestionFillsWithoutSubmittingAndCanBeEdited() throws Exception {
		hint("+33612345678");
		assertEquals("+33612345678", number.getText().toString());
		verify(view, never()).loadUrl(anyString());
		number.setText("+919876543210");
		assertEquals(FairvoiceCountryPicker.label("IN", java.util.Locale.getDefault()),
			((android.widget.Button) activity.findViewById(R.id.fairvoicePhoneCountry)).getText().toString());
		send();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

	@Test public void unsupportedAndInvalidNumbersStayOnEntryWithManualOption() throws Exception {
		hint("+12025550123");
		send();
		assertNotNull(number.getError());
		number.setText("invalid");
		send();
		assertNotNull(number.getError());
		verify(view, never()).loadUrl(anyString());
		activity.findViewById(R.id.fairvoiceLoginChoiceManual).performClick();
		verify(view).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void cancelledSuggestionPreservesTypedNumber() {
		number.setText("+2250701234567");
		flow.requestHint();
		flow.onHintResult(Activity.RESULT_CANCELED, null);
		assertEquals("+2250701234567", number.getText().toString());
		send();
		verify(view).loadUrl("https://cote.fairvoice.net/medic/login");
	}

	@Test public void unavailablePlayServicesLeavesEntryUsable() {
		when(client.getPhoneNumberHintIntent(any())).thenReturn(Tasks.forException(new IllegalStateException("unavailable")));
		flow.requestHint();
		shadowOf(Looper.getMainLooper()).idle();
		assertNotNull(number.getError());
		assertTrue(activity.findViewById(R.id.fairvoiceLoginAutomatic).isEnabled());
		number.setText("+919876543210");
		send();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

	@Test public void cancelledAttemptIgnoresLateSuggestion() throws Exception {
		flow.requestHint();
		coordinator.chooseManualLogin();
		clearInvocations(view);
		Intent data = new Intent();
		when(client.getPhoneNumberFromIntent(data)).thenReturn("+919876543210");
		flow.onHintResult(Activity.RESULT_OK, data);
		assertEquals("", number.getText().toString());
		verify(view, never()).loadUrl(anyString());
	}

	@Test public void routingFailureDisablesSubmissionUntilRetryCompletes() throws Exception {
		java.util.List<java.util.function.Consumer<LoginRouting>> requests = new java.util.ArrayList<>();
		coordinator.setPreparation(callback -> {
			requests.add(callback);
			return mock(LoginRoutingRepository.Subscription.class);
		}, false);
		coordinator.initialize(view);
		number.setText("+919876543210");
		assertFalse(activity.findViewById(R.id.fairvoiceLoginAutomatic).isEnabled());
		send();
		requests.get(0).accept(null);
		assertTrue(activity.findViewById(R.id.fairvoiceLoginChoices).isShown());
		activity.findViewById(R.id.fairvoiceLoginManual).performClick();
		assertEquals(2, requests.size());
		requests.get(1).accept(LoginRoutingTest.configuration());
		assertTrue(activity.findViewById(R.id.fairvoiceLoginAutomatic).isEnabled());
		verify(view, never()).loadUrl(anyString());
		send();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}
	@Test public void repeatedSendTapsNavigateOnlyOnce() {
		number.setText("+2250701234567");
		send();
		send();
		send();
		verify(view, times(1)).loadUrl("https://cote.fairvoice.net/medic/login");
	}

	@Test public void nationalNumberUsesTheChosenCountry() throws Exception {
		hint("+919876543210");
		number.setText("9876543210");
		send();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

	@Test public void countryPickerChangeAppliesToNationalNumber() {
		activity.findViewById(R.id.fairvoicePhoneCountry).performClick();
		android.app.AlertDialog picker = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
		android.widget.ListView list = findList(picker.getWindow().getDecorView());
		String label = FairvoiceCountryPicker.label("FR", java.util.Locale.getDefault());
		for (int index = 0; index < list.getCount(); index++) {
			if (label.equals(list.getItemAtPosition(index).toString())) {
				list.performItemClick(null, index, index);
				break;
			}
		}
		assertFalse(picker.isShowing());
		number.setText("06 12 34 56 78");
		send();
		verify(view).loadUrl("https://cht-staging.fairvoice.net/medic/login");
	}

	private android.widget.ListView findList(android.view.View parent) {
		if (parent instanceof android.widget.ListView) { return (android.widget.ListView) parent; }
		if (parent instanceof android.view.ViewGroup) {
			android.view.ViewGroup group = (android.view.ViewGroup) parent;
			for (int index = 0; index < group.getChildCount(); index++) {
				android.widget.ListView found = findList(group.getChildAt(index));
				if (found != null) { return found; }
			}
		}
		return null;
	}

	@Test public void incompleteInternationalNumberDoesNotChangeCountry() throws Exception {
		hint("+33612345678");
		number.setText("+91");
		assertEquals(FairvoiceCountryPicker.label("FR", java.util.Locale.getDefault()),
			((android.widget.Button) activity.findViewById(R.id.fairvoicePhoneCountry)).getText().toString());
		send();
		assertNotNull(number.getError());
		verify(view, never()).loadUrl(anyString());
		number.setText("+919876543210");
		assertNull(number.getError());
		send();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

}
