package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.webkit.ValueCallback;
import android.webkit.WebView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceLoginCoordinatorTest {
	private static final String LOGIN = "https://cht-staging.fairvoice.net/medic/login";
	private static final String RAUTHY = "https://auth.fairvoice.net/auth/v1/oidc/authorize?state=secret";
	private static final String PHONE = "https://sms-idp.fairvoice.net/sms-idp/authorize";
	private static final String CODE = "https://sms-idp.fairvoice.net/sms-idp/login/start";
	private static final String RETURN = "https://cht-staging.fairvoice.net/";

	private FairvoiceLoginCoordinator coordinator;
	private WebView view;
	private final List<ValueCallback<String>> callbacks = new ArrayList<>();

	@Before
	public void setUp() {
		coordinator = new FairvoiceLoginCoordinator();
		view = mock(WebView.class);
		doAnswer(invocation -> {
			callbacks.add(invocation.getArgument(1));
			return null;
		}).when(view).evaluateJavascript(anyString(), any());
	}

	private void navigate(String url, String result) {
		when(view.getUrl()).thenReturn(url);
		coordinator.onNavigationStarted(url);
		coordinator.onPageReady(view, url);
		if (result != null) {
			callbacks.get(callbacks.size() - 1).onReceiveValue('"' + result + '"');
		}
	}

	@Test
	public void existingSessionDoesNotStartLogin() {
		navigate(RETURN, null);
		assertEquals(FairvoiceLoginCoordinator.State.IDLE, coordinator.getState());
		assertTrue(callbacks.isEmpty());
	}

	@Test
	public void confirmedLoginTracksVisiblePagesAndCompletesOnlyOnCht() {
		navigate(LOGIN, "login");
		assertEquals(FairvoiceLoginCoordinator.State.CHT_LOGIN, coordinator.getState());
		long attempt = coordinator.getAttemptId();
		navigate(RAUTHY, "rauthy");
		assertEquals(FairvoiceLoginCoordinator.State.RAUTHY_SELECTION, coordinator.getState());
		navigate(PHONE, "phone");
		assertEquals(FairvoiceLoginCoordinator.State.PHONE_ENTRY, coordinator.getState());
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		coordinator.onCodeAvailable(coordinator.getNavigationId(), attempt);
		assertEquals(FairvoiceLoginCoordinator.State.CODE_ENTRY, coordinator.getState());
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
	}

	@Test
	public void rejectsLateCallbacksAndDisallowedOrigins() {
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		ValueCallback<String> late = callbacks.get(0);
		navigate("https://evil.example/medic/login", null);
		late.onReceiveValue("\"login\"");
		assertEquals(FairvoiceLoginCoordinator.State.IDLE, coordinator.getState());
		assertEquals(0, coordinator.getAttemptId());
		navigate("http://cht-staging.fairvoice.net/medic/login", null);
		assertTrue(callbacks.size() == 1);
	}

	@Test
	public void actionsAreOncePerNavigationAndAttempt() {
		navigate(LOGIN, "login");
		long navigation = coordinator.getNavigationId();
		long attempt = coordinator.getAttemptId();
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"login\"");
		assertEquals(attempt, coordinator.getAttemptId());
		AtomicInteger count = new AtomicInteger();
		assertTrue(coordinator.runOnce(FairvoiceLoginCoordinator.State.CHT_LOGIN,
			navigation, attempt, "sso", count::incrementAndGet));
		assertFalse(coordinator.runOnce(FairvoiceLoginCoordinator.State.CHT_LOGIN,
			navigation, attempt, "sso", count::incrementAndGet));
		assertEquals(1, count.get());
		navigate(RAUTHY, "rauthy");
		assertFalse(coordinator.runOnce(FairvoiceLoginCoordinator.State.CHT_LOGIN,
			navigation, attempt, "sso", count::incrementAndGet));
		coordinator.destroy();
		assertFalse(coordinator.runOnce(FairvoiceLoginCoordinator.State.RAUTHY_SELECTION,
			coordinator.getNavigationId(), attempt, "provider", count::incrementAndGet));
	}

	@Test
	public void providerErrorLeavesManualPath() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "error");
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
	}

	@Test
	public void lateCodeAndCancellationCannotResumeAttempt() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		long navigation = coordinator.getNavigationId();
		long attempt = coordinator.getAttemptId();
		coordinator.cancel();
		coordinator.onCodeAvailable(navigation, attempt);
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
	}
}
