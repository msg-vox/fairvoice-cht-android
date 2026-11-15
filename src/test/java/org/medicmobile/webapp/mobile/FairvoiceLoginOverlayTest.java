package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.webkit.WebView;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
public class FairvoiceLoginOverlayTest {
	private Activity activity;
	private WebView webView;
	private FairvoiceLoginCoordinator coordinator;
	private FairvoiceLoginOverlay overlay;
	private final List<WebView.VisualStateCallback> visualCallbacks = new ArrayList<>();

	@Before
	public void setup() {
		activity = Robolectric.buildActivity(Activity.class).setup().get();
		activity.setContentView(R.layout.main);
		webView = mock(WebView.class);
		coordinator = mock(FairvoiceLoginCoordinator.class);
		doAnswer(invocation -> {
			visualCallbacks.add(invocation.getArgument(1));
			return null;
		}).when(webView).postVisualStateCallback(anyLong(), any());
		overlay = new FairvoiceLoginOverlay(activity, webView, coordinator);
		doAnswer(invocation -> {
			present(FairvoiceLoginCoordinator.Presentation.FALLBACK);
			return null;
		}).when(coordinator).chooseManualLogin();
	}

	@After
	public void cleanup() {
		overlay.destroy();
		activity.finish();
	}

	private void present(FairvoiceLoginCoordinator.Presentation presentation) {
		overlay.onPresentationChanged(presentation, 0, 0);
	}

	@Test
	public void privacyPolicyOpensInBrowserBeforeLogin() {
		View privacyPolicy = activity.findViewById(R.id.fairvoiceLoginPrivacyPolicy);
		org.junit.Assume.assumeNotNull(privacyPolicy);
		present(FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY);
		assertTrue(privacyPolicy.isShown());
		privacyPolicy.performClick();
		Intent intent = shadowOf(activity).getNextStartedActivity();
		assertEquals(Intent.ACTION_VIEW, intent.getAction());
		assertEquals("https://msg-vox.com/policies/FAIRVOICE_PRIVACY_POLICY.html", intent.getDataString());
		assertTrue(overlay.isVisible());
		verify(coordinator, times(0)).startAutomaticLogin(webView);
		verify(coordinator, times(0)).chooseManualLogin();
	}

	@Test
	public void manualLoginShowsResetWithRealCoordinator() throws Exception {
		overlay.destroy();
		coordinator = new FairvoiceLoginCoordinator(LoginRoutingTest.settings());
		overlay = new FairvoiceLoginOverlay(activity, webView, coordinator);
		coordinator.initialize(webView);
		coordinator.chooseManualLogin();
		coordinator.onNavigationStarted("https://playstore.fairvoice.net/medic/login");
		View reset = activity.findViewById(R.id.fairvoiceLoginReset);
		assertFalse(overlay.isVisible());
		assertEquals(View.VISIBLE, reset.getVisibility());
		try (org.mockito.MockedStatic<FairvoiceLoginReset> resetAction = org.mockito.Mockito.mockStatic(FairvoiceLoginReset.class)) {
			reset.performClick();
			resetAction.verify(() -> FairvoiceLoginReset.restart(webView));
		}
		assertFalse(coordinator.settings().hasSelection());
	}

	@Test
	public void resetRemainsAvailableOnFormsAndFallbackButHidesAfterLogin() {
		when(coordinator.isResetAvailable()).thenReturn(true);
		View reset = activity.findViewById(R.id.fairvoiceLoginReset);
		present(FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY);
		assertEquals(View.VISIBLE, reset.getVisibility());
		present(FairvoiceLoginCoordinator.Presentation.PREPARING);
		present(FairvoiceLoginCoordinator.Presentation.CODE_READY);
		visualCallbacks.get(0).onComplete(0);
		assertEquals(View.VISIBLE, reset.getVisibility());
		present(FairvoiceLoginCoordinator.Presentation.FALLBACK);
		assertEquals(View.VISIBLE, reset.getVisibility());
		reset.performClick();
		verify(coordinator).resetLogin(webView);
		when(coordinator.isResetAvailable()).thenReturn(false);
		present(FairvoiceLoginCoordinator.Presentation.COMPLETE);
		assertEquals(View.GONE, reset.getVisibility());
	}

	@Test
	public void phoneEntryWaitsWithoutTimeoutAndKeepsManualChoice() {
		present(FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY);
		assertEquals(View.GONE, activity.findViewById(R.id.fairvoiceLoginProgress).getVisibility());
		assertEquals(View.VISIBLE, activity.findViewById(R.id.fairvoiceLoginChoices).getVisibility());
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
		assertTrue(overlay.isVisible());
		verify(coordinator, times(0)).chooseManualLogin();
		activity.findViewById(R.id.fairvoiceLoginChoiceManual).performClick();
		verify(coordinator).chooseManualLogin();
	}

	@Test
	@Config(sdk = 24)
	public void readyFormIsRevealedOnlyAfterRendering() {
		assertFalse(overlay.isVisible());
		present(FairvoiceLoginCoordinator.Presentation.PREPARING);
		assertTrue(overlay.isVisible());
		verify(webView).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
		TextView status = activity.findViewById(R.id.fairvoiceLoginStatus);
		assertEquals(activity.getString(R.string.fairvoice_login_preparing), status.getText().toString());
		present(FairvoiceLoginCoordinator.Presentation.PHONE_READY);
		assertTrue(overlay.isVisible());
		visualCallbacks.get(0).onComplete(0);
		assertFalse(overlay.isVisible());
		verify(webView).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
	}

	@Test
	public void earlySmsSubmissionInvalidatesPendingCodeFormReveal() {
		present(FairvoiceLoginCoordinator.Presentation.REQUESTING_CODE);
		present(FairvoiceLoginCoordinator.Presentation.CODE_READY);
		present(FairvoiceLoginCoordinator.Presentation.SIGNING_IN);
		visualCallbacks.get(0).onComplete(0);
		assertTrue(overlay.isVisible());
		present(FairvoiceLoginCoordinator.Presentation.COMPLETE);
		visualCallbacks.get(1).onComplete(0);
		assertFalse(overlay.isVisible());
	}


	@Test
	public void waitingForSmsHasNoOverlayTimeout() {
		present(FairvoiceLoginCoordinator.Presentation.REQUESTING_CODE);
		present(FairvoiceLoginCoordinator.Presentation.CODE_READY);
		visualCallbacks.get(0).onComplete(0);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
		verify(coordinator, times(0)).chooseManualLogin();
		assertFalse(overlay.isVisible());
	}

	@Test
	public void manualActionImmediatelyRevealsWebView() {
		present(FairvoiceLoginCoordinator.Presentation.PREPARING);
		activity.findViewById(R.id.fairvoiceLoginManual).performClick();
		verify(coordinator).chooseManualLogin();
		assertFalse(overlay.isVisible());
	}

	@Test
	public void staleEventsAndDestroyedCallbacksCannotChangeOverlay() {
		overlay.onPresentationChanged(FairvoiceLoginCoordinator.Presentation.PREPARING, 1, 0);
		assertFalse(overlay.isVisible());
		present(FairvoiceLoginCoordinator.Presentation.PREPARING);
		present(FairvoiceLoginCoordinator.Presentation.PHONE_READY);
		overlay.destroy();
		visualCallbacks.get(0).onComplete(0);
		present(FairvoiceLoginCoordinator.Presentation.SIGNING_IN);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1));
		assertFalse(overlay.isVisible());
		verify(coordinator, times(0)).chooseManualLogin();
	}

	@Test public void navigationErrorStaysVisibleAndOffersRetryAndExplicitManualLogin() {
		present(FairvoiceLoginCoordinator.Presentation.ERROR);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
		assertTrue(overlay.isVisible());
		verify(coordinator, times(0)).chooseManualLogin();
		activity.findViewById(R.id.fairvoiceLoginManual).performClick();
		verify(coordinator).retryLogin();
		activity.findViewById(R.id.fairvoiceLoginChoiceManual).performClick();
		verify(coordinator).chooseManualLogin();
	}

	@Test public void startupRoutingUsesPhoneEntryWithPrivacyAndExplicitRetry() {
		org.junit.Assume.assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		java.util.concurrent.atomic.AtomicInteger retries = new java.util.concurrent.atomic.AtomicInteger();
		assertTrue(FairvoiceLoginOverlay.showRoutingReadiness(activity, true, retries::incrementAndGet));
		assertFalse(activity.findViewById(R.id.fairvoiceLoginAutomatic).isEnabled());
		assertFalse(activity.findViewById(R.id.fairvoiceLoginChoiceManual).isEnabled());
		assertTrue(activity.findViewById(R.id.fairvoicePhoneNumber).isShown());
		activity.findViewById(R.id.fairvoiceLoginManual).performClick();
		assertEquals(1, retries.get());
		activity.findViewById(R.id.fairvoiceLoginPrivacyPolicy).performClick();
		assertEquals(Intent.ACTION_VIEW, shadowOf(activity).getNextStartedActivity().getAction());
		assertTrue(FairvoiceLoginOverlay.showRoutingReadiness(activity, false, retries::incrementAndGet));
		assertEquals(View.GONE, activity.findViewById(R.id.fairvoiceLoginManual).getVisibility());
	}

}
