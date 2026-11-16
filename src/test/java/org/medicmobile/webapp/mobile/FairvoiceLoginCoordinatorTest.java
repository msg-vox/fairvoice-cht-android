package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceLoginCoordinatorTest {
	private static final String LOGIN = "https://cote.fairvoice.net/medic/login";
	private static final String RAUTHY = "https://auth.fairvoice.net/auth/v1/oidc/authorize?state=secret";
	private static final String PHONE = "https://users-cote.fairvoice.net/sms-idp/authorize";
	private static final String CODE = "https://users-cote.fairvoice.net/sms-idp/login/start";
	private static final String RETURN = "https://cote.fairvoice.net/";

	private FairvoiceLoginCoordinator coordinator;
	private WebView view;
	private MockedStatic<FairvoiceLoginReset> reset;
	private final List<ValueCallback<String>> callbacks = new ArrayList<>();
	private final List<String> scripts = new ArrayList<>();

	@Before
	public void setUp() throws Exception {
		reset = mockStatic(FairvoiceLoginReset.class);
		RoutedSettingsStore settings = LoginRoutingTest.settings();
		settings.select(settings.routing.backend("cote"), true);
		coordinator = new FairvoiceLoginCoordinator(settings);
		view = mock(WebView.class);
		doAnswer(invocation -> {
			scripts.add(invocation.getArgument(0));
			callbacks.add(invocation.getArgument(1));
			return null;
		}).when(view).evaluateJavascript(anyString(), any());
	}

	@After
	public void tearDown() {
		reset.close();
	}

	private void reopenAfterReset() {
		coordinator = new FairvoiceLoginCoordinator(coordinator.settings());
		assertTrue(coordinator.initialize(view));
	}

	@Test
	public void persistsCookiesBeforeMarkingLoginCompleteAndResumesWithoutNewLogin() {
		CookieManager cookies = mock(CookieManager.class);
		RoutedSettingsStore saved = coordinator.settings();
		doAnswer(invocation -> {
			assertTrue(saved.isLoginPending());
			return null;
		}).when(cookies).flush();
		try (MockedStatic<CookieManager> managers = mockStatic(CookieManager.class)) {
			managers.when(CookieManager::getInstance).thenReturn(cookies);
			navigate(LOGIN, "login");
			navigate(RAUTHY, "rauthy");
			navigate(PHONE, "phone");
			navigate(CODE, "code");
			navigate(RETURN, "complete");
			verify(cookies).flush();
			assertFalse(saved.isLoginPending());
			assertFalse(new FairvoiceLoginCoordinator(saved).initialize(view));
		}
	}

	@Test
	public void dynamicPreparationRetriesWithoutErasingCompletedSession() throws Exception {
		RoutedSettingsStore saved = coordinator.settings();
		saved.markAuthenticated();
		List<java.util.function.Consumer<LoginRouting>> requests = new ArrayList<>();
		coordinator.setPreparation(callback -> { requests.add(callback); return mock(LoginRoutingRepository.Subscription.class); }, false);
		assertFalse(coordinator.initialize(view));
		coordinator.onNavigationStarted(LOGIN);
		assertEquals(1, requests.size());
		assertTrue(coordinator.isPreparationBlocked());
		coordinator.chooseManualLogin();
		assertEquals("cote", saved.selected().id);
		requests.get(0).accept(null);
		assertTrue(coordinator.isPreparationBlocked());
		assertFalse(saved.isLoginPending());
		coordinator.retryPreparation();
		requests.get(1).accept(LoginRoutingTest.configuration());
		assertFalse(coordinator.isPreparationBlocked());
		assertFalse(saved.isLoginPending());
		coordinator.chooseManualLogin();
		assertTrue(saved.isLoginPending());
		assertEquals("manual", saved.selected().id);
	}

	@Test
	public void resetClearsDynamicSelectionAndRetiresCoordinatorBeforeRestart() throws Exception {
		List<java.util.function.Consumer<LoginRouting>> requests = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = mock(LoginRoutingRepository.Subscription.class);
		coordinator.setPreparation(callback -> { requests.add(callback); return subscription; }, true);
		assertTrue(coordinator.initialize(view));
		coordinator.startAutomaticLogin(view);
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		assertTrue(requests.isEmpty());
		RoutedSettingsStore attempt = coordinator.settings();
		reset.when(() -> FairvoiceLoginReset.restart(view)).thenAnswer(invocation -> {
			assertFalse(attempt.hasSelection());
			assertFalse(attempt.isLoginPending());
			assertFalse(coordinator.isResetAvailable());
			return null;
		});
		coordinator.resetLogin(view);
		coordinator.resetLogin(view);
		reset.verify(() -> FairvoiceLoginReset.restart(view));
		coordinator.startAutomaticLogin(view);
		coordinator.onNavigationStarted(LOGIN);
		assertFalse(coordinator.confirmNumber(view, "+919876543210"));
		assertTrue(requests.isEmpty());
	}

	@Test
	public void resetCancelsRoutingRefreshAndIgnoresItsLateResult() throws Exception {
		List<java.util.function.Consumer<LoginRouting>> requests = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = mock(LoginRoutingRepository.Subscription.class);
		coordinator.initialize(view);
		coordinator.chooseManualLogin();
		coordinator.setPreparation(callback -> { requests.add(callback); return subscription; }, false);
		coordinator.onNavigationStarted("https://playstore.fairvoice.net/medic/login");
		assertEquals(1, requests.size());
		coordinator.resetLogin(view);
		verify(subscription).cancel();
		requests.get(0).accept(LoginRoutingTest.configuration());
		assertFalse(coordinator.settings().hasSelection());
		reset.verify(() -> FairvoiceLoginReset.restart(view));
	}

	@Test
	public void changedDestinationAppliesOnlyAfterRestartPreparation() throws Exception {
		coordinator.initialize(view);
		coordinator.startAutomaticLogin(view);
		coordinator.confirmNumber(view, "+2250701234567");
		LoginRouting replacement = LoginRouting.parseJson(LoginRoutingTest.configuration().toJson()
			.replace("cote.fairvoice.net", "replacement.example"));
		assertEquals("https://cote.fairvoice.net", coordinator.settings().getAppUrl());
		coordinator.resetLogin(view);
		reopenAfterReset();
		List<java.util.function.Consumer<LoginRouting>> requests = new ArrayList<>();
		coordinator.setPreparation(callback -> { requests.add(callback); return mock(LoginRoutingRepository.Subscription.class); }, false);
		coordinator.initialize(view);
		requests.get(0).accept(replacement);
		coordinator.startAutomaticLogin(view);
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		assertEquals("https://replacement.example", coordinator.settings().getAppUrl());
	}

	@Test
	public void removedBackendDoesNotEraseSessionAndManualCompletionPersistsSnapshot() throws Exception {
		RoutedSettingsStore saved = coordinator.settings();
		saved.markAuthenticated();
		List<java.util.function.Consumer<LoginRouting>> requests = new ArrayList<>();
		coordinator.setPreparation(callback -> { requests.add(callback); return mock(LoginRoutingRepository.Subscription.class); }, false);
		coordinator.initialize(view);
		coordinator.onNavigationStarted(LOGIN);
		JSONObject document = new JSONObject(LoginRoutingTest.configuration().toJson());
		org.json.JSONArray backends = new org.json.JSONArray();
		org.json.JSONArray original = document.getJSONArray("backends");
		for (int index = 0; index < original.length(); index++) {
			if (!"cote".equals(original.getJSONObject(index).getString("id"))) { backends.put(original.getJSONObject(index)); }
		}
		document.put("backends", backends);
		org.json.JSONArray routes = new org.json.JSONArray();
		original = document.getJSONArray("routes");
		for (int index = 0; index < original.length(); index++) {
			if (!"cote".equals(original.getJSONObject(index).getString("backend"))) { routes.put(original.getJSONObject(index)); }
		}
		document.put("routes", routes);
		requests.get(0).accept(LoginRouting.parseJson(document.toString()));
		assertEquals("cote", saved.selected().id);
		assertFalse(saved.isLoginPending());
		coordinator.chooseManualLogin();
		navigate("https://playstore.fairvoice.net/", "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		assertFalse(coordinator.settings().isLoginPending());
		android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
		RoutedSettingsStore restored = RoutedSettingsStore.dynamic(context.getSharedPreferences("coordinator-test", 0));
		assertEquals("manual", restored.selected().id);
		assertTrue(restored.routing.backend("cote") == null);
		coordinator.onNavigationStarted("https://playstore.fairvoice.net/medic/login");
		assertEquals(2, requests.size());
	}

	private void navigate(String url, String result) {
		when(view.getUrl()).thenReturn(url);
		coordinator.onNavigationStarted(url);
		if (LOGIN.equals(url)) {
			coordinator.startAutomaticLogin(view);
			if (coordinator.getState() == FairvoiceLoginCoordinator.State.PRE_AUTH_PHONE) {
				coordinator.confirmNumber(view, "+2250701234567");
			}
		}
		coordinator.onPageReady(view, url);
		if (result != null) {
			callbacks.get(callbacks.size() - 1).onReceiveValue('"' + result + '"');
		}
	}

	@Test
	public void resetIsAvailableOnUnrecognizedSmsCodeRoutesInManualLogin() {
		coordinator.initialize(view);
		coordinator.chooseManualLogin();
		assertTrue(coordinator.isResetAvailable());
		verify(view).loadUrl("https://playstore.fairvoice.net/medic/login");
		assertTrue(scripts.isEmpty());
		coordinator.resetLogin(view);
		reset.verify(() -> FairvoiceLoginReset.restart(view));
	}

	@Test
	public void resetRemainsAvailableWhenUnrecognizedProviderPageFallsBack() {
		navigate(LOGIN, "login");
		String codeUrl = "https://users-cote.fairvoice.net/sms-idp/login/code";
		when(view.getUrl()).thenReturn(codeUrl);
		coordinator.onNavigationStarted(codeUrl);
		coordinator.onPageReady(view, codeUrl);
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		assertTrue(coordinator.isResetAvailable());
		coordinator.onNavigationStarted("https://example.org/login/verify");
		assertFalse(coordinator.isResetAvailable());
	}

	@Test
	public void resetFromCodeStopsRetrievalAndInvalidatesPendingWork() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		coordinator.setSmsRetriever(retriever);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, null);
		ValueCallback<String> late = callbacks.get(callbacks.size() - 1);
		long attempt = coordinator.getAttemptId();
		clearInvocations(retriever);
		coordinator.resetLogin(view);
		verify(retriever).stop();
		reset.verify(() -> FairvoiceLoginReset.restart(view));
		assertTrue(coordinator.getAttemptId() > attempt);
		late.onReceiveValue("\"code\"");
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
		assertFalse(coordinator.isResetAvailable());
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		int before = scripts.size();
		coordinator.startAutomaticLogin(view);
		assertEquals(before, scripts.size());
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
	}

	@Test
	public void resetAllowsChangingManualChoiceToAutomaticLogin() {
		coordinator.initialize(view);
		coordinator.chooseManualLogin();
		coordinator.resetLogin(view);
		reopenAfterReset();
		coordinator.startAutomaticLogin(view);
		assertTrue(scripts.isEmpty());
		assertTrue(coordinator.confirmNumber(view, "+919876543210"));
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

	@Test
	public void resetIsUnavailableOutsideLoginAndAfterCompletion() {
		coordinator.onNavigationStarted(RETURN);
		assertFalse(coordinator.isResetAvailable());
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(RETURN, "complete");
		assertFalse(coordinator.isResetAvailable());
		clearInvocations(view);
		coordinator.resetLogin(view);
		verify(view, times(0)).loadUrl(anyString());
	}

	@Test
	public void waitsForChoiceBeforeStartingSso() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		assertEquals(FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY, events.get(events.size() - 1));
		assertTrue(scripts.isEmpty());
		coordinator.startAutomaticLogin(view);
		assertTrue(scripts.isEmpty());
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(0).onReceiveValue("\"login\"");
		assertTrue(scripts.get(1).contains("button.click()"));
		coordinator.startAutomaticLogin(view);
		assertEquals(2, scripts.size());
	}

	@Test
	public void successfulSmsReturnDoesNotAskForLoginChoiceAgain() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		// The server can revisit its login URL during the successful callback chain.
		navigate(RETURN + "medic/login/oidc?code=secret", null);
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		assertEquals(FairvoiceLoginCoordinator.Presentation.SIGNING_IN, events.get(events.size() - 1));
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"login\"");
		assertTrue(scripts.get(scripts.size() - 1).contains("button.click()"));
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		assertEquals(FairvoiceLoginCoordinator.Presentation.COMPLETE, events.get(events.size() - 1));
		assertEquals(2, events.stream().filter(event -> event == FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY).count());
		// Logging out starts a fresh flow and offers the choice again.
		coordinator.onNavigationStarted(LOGIN);
		assertEquals(FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY, events.get(events.size() - 1));
	}

	@Test
	public void logoutAndSmsProviderCallbackKeepAutomaticSelection() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(RETURN, "complete");
		// Logout, then explicitly select automatic login for the second attempt.
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		coordinator.startAutomaticLogin(view);
		coordinator.confirmNumber(view, "+2250701234567");
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"login\"");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		int count = scripts.size();
		navigate("https://auth.fairvoice.net/auth/v1/providers/callback", null);
		assertEquals(count, scripts.size());
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		// CHT may return its login form once before the provider session completes.
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"login\"");
		assertTrue(scripts.get(scripts.size() - 1).contains("button.click()"));
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		assertEquals(FairvoiceLoginCoordinator.Presentation.COMPLETE, events.get(events.size() - 1));
		assertEquals(3, events.stream().filter(event -> event == FairvoiceLoginCoordinator.Presentation.NUMBER_ENTRY).count());
	}

	@Test
	public void automaticChoiceSurvivesLoginRedirectBeforeFirstProbe() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		coordinator.onNavigationStarted(LOGIN);
		coordinator.startAutomaticLogin(view);
		coordinator.confirmNumber(view, "+2250701234567");
		coordinator.onNavigationStarted(LOGIN);
		assertEquals(FairvoiceLoginCoordinator.Presentation.SIGNING_IN, events.get(events.size() - 1));
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(0).onReceiveValue("\"login\"");
		assertTrue(scripts.get(1).contains("button.click()"));
	}

	@Test
	public void manualChoiceLeavesServerLoginAndSsoUnderUserControl() {
		when(view.getUrl()).thenReturn(LOGIN);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.onPageReady(view, LOGIN);
		coordinator.chooseManualLogin();
		coordinator.onPageReady(view, LOGIN);
		coordinator.startAutomaticLogin(view);
		navigate(RAUTHY, null);
		navigate(LOGIN, null);
		assertTrue(scripts.isEmpty());
		assertEquals(FairvoiceLoginCoordinator.State.MANUAL_FALLBACK, coordinator.getState());
	}

	@Test
	public void phoneHintStartsOnceAndCannotSubmitAfterLeavingForm() {
		FairvoiceLoginCoordinator.PhoneFormListener listener = mock(FairvoiceLoginCoordinator.PhoneFormListener.class);
		coordinator.setPhoneFormListener(listener);
		coordinator.onNavigationStarted(LOGIN);
		coordinator.startAutomaticLogin(view);
		long navigation = coordinator.getNavigationId();
		long attempt = coordinator.getAttemptId();
		verify(listener).onPhoneFormReady(view, navigation, attempt);
		assertTrue(scripts.isEmpty());
		assertTrue(coordinator.isPreAuthCurrent(navigation, attempt));
		coordinator.confirmNumber(view, "+2250701234567");
		assertFalse(coordinator.isPreAuthCurrent(navigation, attempt));
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		verify(listener, times(1)).onPhoneFormReady(view, navigation, attempt);
		assertTrue(scripts.get(scripts.size() - 1).contains("+2250701234567"));
		navigate(CODE, "code");
		assertFalse(coordinator.submitPhoneNumber(view, "+447911123456"));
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
		coordinator.startAutomaticLogin(view);
		coordinator.confirmNumber(view, "+2250701234567");
		coordinator.onPageReady(view, LOGIN);
		ValueCallback<String> late = callbacks.get(0);
		navigate("https://evil.example/medic/login", null);
		late.onReceiveValue("\"login\"");
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		assertTrue(coordinator.getAttemptId() > 0);
		navigate("http://cote.fairvoice.net/medic/login", null);
		assertTrue(callbacks.size() == 1);
	}

	@Test
	public void returnHashChangedBeforePageFinishedStillCompletes() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		coordinator.onNavigationStarted(RETURN);
		when(view.getUrl()).thenReturn(RETURN + "#/tasks");
		coordinator.onPageReady(view, RETURN + "#/tasks");
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"complete\"");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
	}

	@Test
	public void secondLoginWithHashChangedDuringProbeStillRevealsApp() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		navigate(RETURN, null);
		when(view.getUrl()).thenReturn(RETURN + "#/contacts");
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"complete\"");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		assertEquals(FairvoiceLoginCoordinator.Presentation.COMPLETE, events.get(events.size() - 1));
	}

	@Test
	public void returnProbeContinuesPollingAfterHashChanges() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		doAnswer(invocation -> {
			Runnable probe = invocation.getArgument(0);
			probe.run();
			return true;
		}).when(view).postDelayed(any(), anyLong());
		navigate(RETURN, null);
		when(view.getUrl()).thenReturn(RETURN + "#/tasks");
		int count = callbacks.size();
		callbacks.get(count - 1).onReceiveValue("\"\"");
		assertEquals(count + 1, callbacks.size());
		callbacks.get(count).onReceiveValue("\"complete\"");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
	}

	@Test
	public void returnProbeRejectsOtherDocumentsAndNewNavigations() {
		String[] changedUrls = { RETURN + "?other=1#/tasks", RETURN + "medic/login",
			"https://evil.example/#/tasks" };
		for (String changedUrl : changedUrls) {
			navigate(LOGIN, "login");
			navigate(RETURN, null);
			when(view.getUrl()).thenReturn(changedUrl);
			callbacks.get(callbacks.size() - 1).onReceiveValue("\"complete\"");
			assertEquals(FairvoiceLoginCoordinator.State.CHT_LOGIN, coordinator.getState());
		}
		navigate(LOGIN, "login");
		navigate(RETURN, null);
		ValueCallback<String> late = callbacks.get(callbacks.size() - 1);
		coordinator.onNavigationStarted(RETURN + "#/tasks");
		when(view.getUrl()).thenReturn(RETURN + "#/tasks");
		late.onReceiveValue("\"complete\"");
		assertEquals(FairvoiceLoginCoordinator.State.CHT_LOGIN, coordinator.getState());
	}

	@Test
	public void phoneSubmissionStillRequiresExactUrlIncludingHash() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		when(view.getUrl()).thenReturn(PHONE + "#changed");
		assertFalse(coordinator.submitPhoneNumber(view, "+447700900000"));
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
			navigation, attempt, "test-action", count::incrementAndGet));
		assertFalse(coordinator.runOnce(FairvoiceLoginCoordinator.State.CHT_LOGIN,
			navigation, attempt, "test-action", count::incrementAndGet));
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
		navigate(CODE, "code");
		String verifyUrl = CODE.replace("login/start", "login/verify");
		when(view.getUrl()).thenReturn(verifyUrl);
		coordinator.onNavigationStarted(verifyUrl);
		coordinator.onHttpError(verifyUrl, 401);
		assertFalse(coordinator.getState() == FairvoiceLoginCoordinator.State.NAVIGATION_ERROR);
		coordinator.onPageReady(view, verifyUrl);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"error\"");
		assertTrue(coordinator.requiresFreshProviderLogin());
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		assertEquals("cote", coordinator.settings().selected().id);
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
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

	@Test
	public void cancellationStopsSmsListening() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		coordinator.setSmsRetriever(retriever);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		clearInvocations(retriever);
		coordinator.cancel();
		verify(retriever).stop();
	}

	@Test
	public void codeCapturedBeforeCodePageIsRecognizedWhenFormAppears() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		coordinator.setSmsRetriever(retriever);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		when(retriever.hasCode(coordinator.getAttemptId())).thenReturn(true);
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.State.CODE_ENTRY, coordinator.getState());
	}

	@Test
	public void clicksConfirmedLoginAndProviderOnlyOncePerPage() {
		navigate(LOGIN, "login");
		assertEquals(2, scripts.size());
		assertTrue(scripts.get(1).contains("button.click()"));
		coordinator.onPageReady(view, LOGIN);
		callbacks.get(2).onReceiveValue("\"login\"");
		assertEquals(3, scripts.size());
		navigate(RAUTHY, "rauthy");
		assertEquals(5, scripts.size());
		assertTrue(scripts.get(4).contains("Fairvoice SMS Cote"));
		assertTrue(scripts.get(4).contains("matches[0].click()"));
	}

	@Test
	public void missingActionElementFallsBackWithoutSubmittingAgain() {
		navigate(LOGIN, "login");
		callbacks.get(1).onReceiveValue("\"missing\"");
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		coordinator.onPageReady(view, LOGIN);
		assertEquals(2, scripts.size());
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test
	public void smsRoutesAndFormActionsUseConfiguredPrefix() throws Exception {
		JSONObject document = new JSONObject(LoginRoutingTest.configuration().toJson());
		document.getJSONArray("backends").getJSONObject(0)
			.put("smsOrigin", "https://users-cote.fairvoice.net/identity/text/");
		LoginRouting routing = LoginRouting.parseJson(document.toString());
		android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
		RoutedSettingsStore settings = new RoutedSettingsStore(
			context.getSharedPreferences("custom-sms-path", 0), routing);
		settings.select(routing.backend("cote"), true);
		coordinator = new FairvoiceLoginCoordinator(settings);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE.replace("/sms-idp/", "/identity/text/"), "phone");
		assertEquals(FairvoiceLoginCoordinator.State.PHONE_ENTRY, coordinator.getState());
		String phoneScript = scripts.get(scripts.size() - 1);
		assertTrue(phoneScript.contains(JSONObject.quote("/identity/text/login/start")));
		assertFalse(phoneScript.contains("/sms-idp/"));
		navigate(CODE.replace("/sms-idp/", "/identity/text/"), "code");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		coordinator.onCodeAvailable(coordinator.getNavigationId(), coordinator.getAttemptId());
		assertTrue(coordinator.submitCode(view, "123456"));
		assertTrue(scripts.get(scripts.size() - 1).contains(JSONObject.quote("/identity/text/login/verify")));
		assertFalse(scripts.get(scripts.size() - 1).contains("/sms-idp/"));
	}

	@Test
	public void phoneAndCodeSubmissionAreScopedAndQuoted() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		String number = "+2250701234567";
		assertFalse(coordinator.submitPhoneNumber(view, number));
		String phoneScript = scripts.get(scripts.size() - 1);
		assertTrue(phoneScript.contains("input.value=" + JSONObject.quote(number)));
		assertTrue(phoneScript.contains("dispatchEvent(new Event('input'"));
		assertTrue(phoneScript.contains("dispatchEvent(new Event('change'"));
		assertFalse(coordinator.submitPhoneNumber(view, number));
		navigate(CODE, "code");
		long navigation = coordinator.getNavigationId();
		long attempt = coordinator.getAttemptId();
		assertFalse(coordinator.submitCode(view, "123456"));
		coordinator.onCodeAvailable(navigation, attempt);
		assertTrue(coordinator.submitCode(view, "123456"));
		assertTrue(scripts.get(scripts.size() - 1).contains("input.value=\"123456\""));
		assertFalse(coordinator.submitCode(view, "123456"));
	}

	@Test
	public void staleActionResultCannotChangeNextPage() {
		navigate(LOGIN, "login");
		ValueCallback<String> loginAction = callbacks.get(1);
		navigate(RAUTHY, "rauthy");
		loginAction.onReceiveValue("\"missing\"");
		assertEquals(FairvoiceLoginCoordinator.State.RAUTHY_SELECTION, coordinator.getState());
	}

	@Test
	public void repeatedPhoneAndCodePageReadyEventsKeepFormsAvailable() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		coordinator.onPageReady(view, PHONE);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"phone\"");
		assertEquals(FairvoiceLoginCoordinator.State.PHONE_ENTRY, coordinator.getState());
		navigate(CODE, "code");
		coordinator.onPageReady(view, CODE);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"code\"");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
	}

	@Test
	public void submittedPhoneNumberDoesNotReshowDialogOnPhoneFormReturn() {
		FairvoiceLoginCoordinator.PhoneFormListener listener = mock(FairvoiceLoginCoordinator.PhoneFormListener.class);
		coordinator.setPhoneFormListener(listener);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(PHONE, "phone");
		verify(listener, times(1)).onPhoneFormReady(any(), anyLong(), anyLong());
		assertEquals(1, scripts.stream().filter(script -> script.contains("input.value=\"+225")).count());
	}

	@Test
	public void presentationCoversSubmissionsAndRevealsReadyForms() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		assertEquals(FairvoiceLoginCoordinator.Presentation.HIDDEN, events.get(events.size() - 1));
		navigate(LOGIN, "login");
		assertEquals(FairvoiceLoginCoordinator.Presentation.PREPARING, events.get(events.size() - 1));
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		assertFalse(coordinator.submitPhoneNumber(view, "+447700900000"));
		assertEquals(FairvoiceLoginCoordinator.Presentation.REQUESTING_CODE, events.get(events.size() - 1));
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.Presentation.CODE_READY, events.get(events.size() - 1));
		coordinator.onCodeAvailable(coordinator.getNavigationId(), coordinator.getAttemptId());
		assertTrue(coordinator.submitCode(view, "123456"));
		assertEquals(FairvoiceLoginCoordinator.Presentation.SIGNING_IN, events.get(events.size() - 1));
		navigate(RETURN + "medic/login/oidc?code=secret", null);
		assertEquals(FairvoiceLoginCoordinator.Presentation.SIGNING_IN, events.get(events.size() - 1));
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.Presentation.COMPLETE, events.get(events.size() - 1));
	}

	@Test
	public void cancellationInvalidatesPendingPresentationCallbacks() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, null);
		ValueCallback<String> late = callbacks.get(0);
		coordinator.cancel();
		int count = events.size();
		late.onReceiveValue("\"login\"");
		assertEquals(count, events.size());
		assertEquals(FairvoiceLoginCoordinator.Presentation.FALLBACK, events.get(count - 1));
	}

	@Test
	public void existingProviderSessionCannotSkipConfirmedPhone() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
		assertTrue(coordinator.settings().isLoginPending());
	}

	@Test
	public void loadFailureCancelsOnlyTheCurrentNavigation() {
		navigate(LOGIN, "login");
		coordinator.onLoadFailed("https://example.org/old-page");
		assertEquals(FairvoiceLoginCoordinator.State.CHT_LOGIN, coordinator.getState());
		coordinator.onLoadFailed(LOGIN);
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
	}

	@Test
	public void bufferedSmsIsSubmittedImmediatelyWhenTheCodeFormAppears() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		coordinator.setSmsRetriever(retriever);
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		long attempt = coordinator.getAttemptId();
		when(retriever.hasCode(attempt)).thenReturn(true);
		when(retriever.takeCode(attempt)).thenReturn("123456");
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.Presentation.SIGNING_IN, events.get(events.size() - 1));
		assertTrue(scripts.get(scripts.size() - 1).contains("input.value=\"123456\""));
		int count = scripts.size();
		coordinator.onCodeAvailable(coordinator.getNavigationId(), attempt);
		assertEquals(count, scripts.size());
	}

	@Test
	public void missingLoginElementsReleaseTheProvisionalOverlay() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		doAnswer(invocation -> {
			Runnable probe = invocation.getArgument(0);
			probe.run();
			return true;
		}).when(view).postDelayed(any(), anyLong());
		doAnswer(invocation -> {
			ValueCallback<String> callback = invocation.getArgument(1);
			callback.onReceiveValue("\"\"");
			return null;
		}).when(view).evaluateJavascript(anyString(), any());
		navigate(LOGIN, null);
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		assertEquals(FairvoiceLoginCoordinator.Presentation.FALLBACK, events.get(events.size() - 1));
	}

	@Test
	public void allCallingCodesResolveBeforeAnyBackendOrProviderRequest() throws Exception {
		String[][] routes = {
			{ "+2250701234567", "cote", "Fairvoice SMS Cote" },
			{ "+919876543210", "hredd", "Fairvoice SMS HREDD" },
			{ "+447911123456", "staging", "Fairvoice SMS" },
			{ "+33612345678", "staging", "Fairvoice SMS" }
		};
		for (String[] route : routes) {
			RoutedSettingsStore settings = LoginRoutingTest.settings();
			FairvoiceLoginCoordinator flow = new FairvoiceLoginCoordinator(settings);
			clearInvocations(view);
			assertTrue(flow.initialize(view));
			flow.startAutomaticLogin(view);
			verify(view, times(0)).loadUrl(anyString());
			assertTrue(flow.confirmNumber(view, route[0]));
			assertEquals(route[1], settings.selected().id);
			verify(view).loadUrl(settings.selected().loginUrl());
			assertTrue(flow.providerScript(false).contains(route[2]));
			assertTrue(flow.providerScript(true).contains(route[2]));
		}
	}

	@Test
	public void interruptedLoginRestartsAtChoicesButCompletedSessionRestores() throws Exception {
		RoutedSettingsStore settings = LoginRoutingTest.settings();
		settings.select(settings.routing.backend("hredd"), true);
		FairvoiceLoginCoordinator restarted = new FairvoiceLoginCoordinator(settings);
		assertTrue(restarted.initialize(view));
		assertFalse(settings.hasSelection());
		verify(view, times(0)).loadUrl(anyString());
		settings.select(settings.routing.backend("hredd"), true);
		settings.markAuthenticated();
		assertFalse(new FairvoiceLoginCoordinator(settings).initialize(view));
		assertEquals("https://hredd.fairvoice.net", settings.getAppUrl());
	}

	@Test
	public void resetDiscardsOldNumberAndCallbacksBeforeSelectingAnotherBackend() {
		navigate(LOGIN, "login");
		ValueCallback<String> old = callbacks.get(callbacks.size() - 1);
		coordinator.resetLogin(view);
		reopenAfterReset();
		coordinator.startAutomaticLogin(view);
		assertFalse(coordinator.settings().hasSelection());
		assertTrue(coordinator.confirmNumber(view, "+919876543210"));
		old.onReceiveValue("\"missing\"");
		assertEquals(FairvoiceLoginCoordinator.State.CHT_LOGIN, coordinator.getState());
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
		int count = scripts.size();
		coordinator.onPageReady(view, LOGIN);
		assertEquals(count, scripts.size());
	}

	@Test
	public void smsRetrievalStartsOnceAfterProviderFormAndRejectsLateReadiness() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		List<FairvoiceSmsRetriever.StartCallback> ready = new ArrayList<>();
		doAnswer(invocation -> { ready.add(invocation.getArgument(1)); return null; })
			.when(retriever).start(anyLong(), any());
		coordinator.setSmsRetriever(retriever);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		verify(retriever, times(0)).start(anyLong(), any());
		navigate(PHONE, "phone");
		coordinator.onPageReady(view, PHONE);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"phone\"");
		verify(retriever, times(1)).start(anyLong(), any());
		coordinator.chooseManualLogin();
		int count = scripts.size();
		ready.get(0).onReady();
		assertEquals(count, scripts.size());
		verify(view).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void progressTimeoutIsNotExtendedByRedirects() {
		navigate(LOGIN, "login");
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20));
		navigate(RAUTHY, "rauthy");
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10));
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void unavailableSmsStartStillRequestsCodeOnTheSelectedProvider() {
		FairvoiceSmsRetriever retriever = mock(FairvoiceSmsRetriever.class);
		doAnswer(invocation -> {
			coordinator.onSmsUnavailable(invocation.getArgument(0), invocation.getArgument(1));
			return null;
		}).when(retriever).start(anyLong(), any());
		coordinator.setSmsRetriever(retriever);
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		assertTrue(scripts.get(scripts.size() - 1).contains("input.value="));
		navigate(CODE, "code");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		assertEquals("cote", coordinator.settings().selected().id);
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void smsTimeoutKeepsCodeFormAndManualCodeCanComplete() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		long attempt = coordinator.getAttemptId();
		coordinator.onSmsListening(attempt);
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(5));
		assertEquals(attempt, coordinator.getAttemptId());
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		assertEquals("cote", coordinator.settings().selected().id);
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
		assertFalse(coordinator.settings().isLoginPending());
		verify(view, times(0)).loadUrl("https://playstore.fairvoice.net/medic/login");
	}

	@Test public void navigationErrorRetiresCallbacksAndRetryRequiresAnotherSubmission() {
		List<FairvoiceLoginCoordinator.Presentation> events = new ArrayList<>();
		coordinator.setPresentationListener((presentation, navigation, attempt) -> events.add(presentation));
		navigate(LOGIN, "login");
		ValueCallback<String> late = callbacks.get(callbacks.size() - 1);
		long attempt = coordinator.getAttemptId();
		coordinator.onLoadFailed(LOGIN);
		assertEquals(FairvoiceLoginCoordinator.Presentation.ERROR, events.get(events.size() - 1));
		assertTrue(coordinator.getAttemptId() > attempt);
		late.onReceiveValue("\"missing\"");
		coordinator.onSmsUnavailable(attempt, () -> { throw new AssertionError("late SMS callback"); });
		coordinator.onNavigationStarted(RETURN);
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		clearInvocations(view);
		coordinator.retryLogin();
		assertEquals(FairvoiceLoginCoordinator.State.PRE_AUTH_PHONE, coordinator.getState());
		verify(view, times(0)).loadUrl(anyString());
		assertTrue(coordinator.confirmNumber(view, "+919876543210"));
		verify(view).loadUrl("https://hredd.fairvoice.net/medic/login");
	}

	@Test public void missingPhoneActionCannotApproveRetainedProviderSessionAfterRecovery() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"missing\"");
		assertEquals(FairvoiceLoginCoordinator.Mode.PROVIDER, coordinator.getMode());
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		assertTrue(coordinator.settings().isLoginPending());
	}

	@Test public void providerRecoveryRejectsLateAutomaticCode() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		long attempt = coordinator.getAttemptId();
		long navigation = coordinator.getNavigationId();
		coordinator.onPageReady(view, CODE);
		callbacks.get(callbacks.size() - 1).onReceiveValue("\"error\"");
		int before = scripts.size();
		coordinator.onCodeAvailable(navigation, attempt);
		assertFalse(coordinator.submitCode(view, "123456"));
		assertEquals(before, scripts.size());
		navigate(RETURN, "complete");
		assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, coordinator.getState());
	}

	@Test public void missingVerificationEndpointShowsPersistentNavigationError() {
		navigate(LOGIN, "login");
		navigate(RAUTHY, "rauthy");
		navigate(PHONE, "phone");
		navigate(CODE, "code");
		String url = CODE.replace("login/start", "login/verify");
		coordinator.onNavigationStarted(url);
		coordinator.onHttpError(url, 404);
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		assertEquals("cote", coordinator.settings().selected().id);
	}

	@Test public void lateAndDuplicateFailuresDoNotReplaceNativeRecoveryScreens() {
		coordinator.initialize(view);
		assertTrue(coordinator.onLoadFailed(LOGIN));
		assertEquals(FairvoiceLoginCoordinator.State.PRE_AUTH_PHONE, coordinator.getState());
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		assertTrue(coordinator.onLoadFailed(LOGIN));
		assertTrue(coordinator.onLoadFailed(LOGIN));
		assertEquals(FairvoiceLoginCoordinator.State.NAVIGATION_ERROR, coordinator.getState());
		assertEquals("cote", coordinator.settings().selected().id);
	}

}
