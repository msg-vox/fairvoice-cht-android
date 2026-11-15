package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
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
import org.robolectric.shadows.ShadowAlertDialog;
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

	@Before public void setup() throws Exception {
		activity = Robolectric.buildActivity(Activity.class).setup().get();
		view = mock(WebView.class);
		coordinator = new FairvoiceLoginCoordinator(LoginRoutingTest.settings());
		client = mock(SignInClient.class);
		when(client.getPhoneNumberHintIntent(any())).thenReturn(new TaskCompletionSource<PendingIntent>().getTask());
		flow = new FairvoicePhoneNumberFlow(activity, coordinator, client);
		coordinator.setPhoneFormListener(flow);
		coordinator.initialize(view);
		coordinator.startAutomaticLogin(view);
	}

	@After public void cleanup() {
		coordinator.destroy();
		activity.finish();
	}

	private EditText input(View parent) {
		if (parent instanceof EditText) { return (EditText) parent; }
		if (parent instanceof ViewGroup) {
			ViewGroup group = (ViewGroup) parent;
			for (int index = 0; index < group.getChildCount(); index++) {
				EditText result = input(group.getChildAt(index));
				if (result != null) { return result; }
			}
		}
		return null;
	}

	private AlertDialog hint(String number) throws Exception {
		Intent data = new Intent();
		when(client.getPhoneNumberFromIntent(data)).thenReturn(number);
		flow.onHintResult(Activity.RESULT_OK, data);
		shadowOf(Looper.getMainLooper()).idle();
		return ShadowAlertDialog.getLatestAlertDialog();
	}

	@Test public void hintIsConfirmedBeforeBackendNavigationAndCanBeEdited() throws Exception {
		AlertDialog dialog = hint("+33612345678");
		verify(view, never()).loadUrl(anyString());
		EditText number = input(dialog.getWindow().getDecorView());
		number.setText("+919876543210");
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
		assertNotNull(number.getError()); // The explicit country change requires confirmation.
		verify(view, never()).loadUrl(anyString());
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
		assertFalse(dialog.isShowing());
	}

	@Test public void unsupportedAndInvalidNumbersStayOnEntryWithManualOption() throws Exception {
		AlertDialog dialog = hint("+12025550123");
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
		EditText number = input(dialog.getWindow().getDecorView());
		assertNotNull(number.getError());
		number.setText("invalid");
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
		assertTrue(dialog.isShowing());
		verify(view, never()).loadUrl(anyString());
		dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
		shadowOf(Looper.getMainLooper()).idle();
		verify(view).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void cancelledHintAllowsTypedNumber() {
		flow.onHintResult(Activity.RESULT_CANCELED, null);
		shadowOf(Looper.getMainLooper()).idle();
		AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
		input(dialog.getWindow().getDecorView()).setText("+2250701234567");
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
		// An initial locale suggestion may differ from the explicitly typed country.
		if (dialog.isShowing()) { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); }
		verify(view).loadUrl("https://cote.fairvoice.net/medic/login");
	}

	@Test public void unavailablePlayServicesAllowsEntry() {
		coordinator.chooseManualLogin();
		coordinator.initialize(view);
		when(client.getPhoneNumberHintIntent(any())).thenReturn(Tasks.forException(new IllegalStateException("unavailable")));
		coordinator.startAutomaticLogin(view);
		shadowOf(Looper.getMainLooper()).idle();
		assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
	}

	@Test public void cancelledAttemptIgnoresLateHint() throws Exception {
		coordinator.chooseManualLogin();
		clearInvocations(view);
		hint("+919876543210");
		verify(view, never()).loadUrl(anyString());
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
	}
}
