package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.WebView;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

/** Exercises publication, revalidation, durable caching and login boundaries together. */
@RunWith(RobolectricTestRunner.class)
public class LoginRoutingLifecycleTest {
	@Rule public TemporaryFolder directory = new TemporaryFolder();
	private final ExecutorService network = Executors.newSingleThreadExecutor();
	private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
	private final Queue<Runnable> work = new ArrayDeque<>();
	private final List<String> validators = new ArrayList<>();
	private SharedPreferences preferences;
	private LoginRoutingRepository repository;
	private LoginRoutingCache cache;
	private String published;
	private String etag = "\"v1\"";
	private boolean offline;
	private FairvoiceLoginCoordinator coordinator;
	private final WebView view = mock(WebView.class);

	@Before public void setup() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		preferences = context.getSharedPreferences("routing-lifecycle", Context.MODE_PRIVATE);
		preferences.edit().clear().commit();
		published = LoginRoutingFetcherTest.fixture();
		cache = new LoginRoutingCache(new java.io.File(directory.newFolder(), "routing.json"));
		LoginRoutingFetcher fetcher = new LoginRoutingFetcher((endpoint, validator) -> {
			validators.add(validator);
			if (offline) { throw new IOException("Offline controlled transport"); }
			LoginRoutingFetcherTest.Response response = new LoginRoutingFetcherTest.Response(published);
			response.status = etag.equals(validator) ? 304 : 200;
			response.etag = etag;
			return response;
		}, deadlines, () -> System.nanoTime() / 1_000_000, network);
		repository = new LoginRoutingRepository(cache, fetcher, work::add, Runnable::run);
	}

	@After public void cleanup() {
		if (coordinator != null) { coordinator.destroy(); }
		network.shutdownNow();
		deadlines.shutdownNow();
	}

	private void createCoordinator(RoutedSettingsStore settings) {
		coordinator = new FairvoiceLoginCoordinator(settings);
		coordinator.setPreparation(callback -> repository.refresh(LoginRoutingFetcherTest.ENDPOINT,
			result -> callback.accept(result.state == LoginRoutingRepository.State.VALID ? result.document.routing : null)), false);
	}

	private void backgroundRefresh() {
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		work.remove().run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(0).state);
		subscription.cancel();
	}

	private void page(String url, String result) {
		org.mockito.Mockito.when(view.getUrl()).thenReturn(url);
		coordinator.onNavigationStarted(url);
		coordinator.onPageReady(view, url);
		org.mockito.ArgumentCaptor<android.webkit.ValueCallback<String>> callback =
			org.mockito.ArgumentCaptor.forClass(android.webkit.ValueCallback.class);
		org.mockito.Mockito.verify(view, org.mockito.Mockito.atLeastOnce()).evaluateJavascript(
			org.mockito.ArgumentMatchers.anyString(), callback.capture());
		callback.getValue().onReceiveValue(org.json.JSONObject.quote(result));
	}

	private void publishReplacement() {
		published = published.replace("cote.fairvoice.net", "replacement.example")
			.replace("Fairvoice SMS Cote", "Replacement SMS");
		etag = "\"v2\"";
	}

	@Test public void publicationDuringLoginDoesNotChangeAttemptOrManualFallback() throws Exception {
		createCoordinator(new RoutedSettingsStore(preferences, LoginRouting.parseJson(published), false));
		assertTrue(coordinator.initialize(view));
		assertTrue(coordinator.isPreparationBlocked());
		work.remove().run();
		assertFalse(coordinator.isPreparationBlocked());
		coordinator.startAutomaticLogin(view);
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		RoutedSettingsStore attempt = coordinator.settings();
		page(attempt.selected().loginUrl(), "login");
		page(attempt.selected().authOrigin + "/auth/v1/oidc/authorize", "rauthy");
		page(attempt.selected().smsOrigin + "authorize", "phone");
		page(attempt.selected().smsOrigin + "login/start", "code");
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		publishReplacement();
		backgroundRefresh();
		assertEquals("https://replacement.example", cache.read().routing.backend("cote").origin);
		assertSame(attempt, coordinator.settings());
		assertEquals(FairvoiceLoginCoordinator.State.AWAITING_SMS, coordinator.getState());
		assertEquals("Fairvoice SMS Cote", attempt.selected().provider);
		assertEquals("https://users-cote.fairvoice.net/sms-idp/", attempt.selected().smsOrigin);
		coordinator.chooseManualLogin();
		assertSame(attempt, coordinator.settings());
		assertEquals(2, validators.size());
		try (org.mockito.MockedStatic<FairvoiceLoginReset> reset = org.mockito.Mockito.mockStatic(FairvoiceLoginReset.class)) {
			coordinator.resetLogin(view);
			reset.verify(() -> FairvoiceLoginReset.restart(view));
		}
		assertFalse(attempt.hasSelection());
		createCoordinator(new RoutedSettingsStore(preferences, cache.read().routing, false));
		assertTrue(coordinator.initialize(view));
		work.remove().run();
		coordinator.startAutomaticLogin(view);
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		assertEquals("https://replacement.example", coordinator.settings().getAppUrl());
		assertEquals("Replacement SMS", coordinator.settings().selected().provider);
		assertEquals(java.util.Arrays.asList(null, "\"v1\"", "\"v2\""), validators);
	}

	@Test public void offlineSessionKeepsOriginalSnapshotUntilReplacementIsSelected() throws Exception {
		RoutedSettingsStore saved = new RoutedSettingsStore(preferences, LoginRouting.parseJson(published));
		saved.select(saved.routing.backend("cote"), true);
		saved.markAuthenticated();
		backgroundRefresh();
		publishReplacement();
		backgroundRefresh();
		RoutedSettingsStore restarted = RoutedSettingsStore.dynamic(preferences);
		assertEquals("https://cote.fairvoice.net", restarted.getAppUrl());
		createCoordinator(restarted);
		offline = true;
		assertFalse(coordinator.initialize(view));
		assertTrue(work.isEmpty());
		coordinator.onNavigationStarted(restarted.selected().loginUrl());
		work.remove().run();
		assertTrue(coordinator.isPreparationBlocked());
		assertFalse(RoutedSettingsStore.dynamic(preferences).isLoginPending());
		offline = false;
		coordinator.retryPreparation();
		work.remove().run();
		assertFalse(coordinator.isPreparationBlocked());
		assertEquals("https://cote.fairvoice.net", RoutedSettingsStore.dynamic(preferences).getAppUrl());
		coordinator.startAutomaticLogin(view);
		assertTrue(coordinator.confirmNumber(view, "+2250701234567"));
		assertEquals("https://replacement.example", RoutedSettingsStore.dynamic(preferences).getAppUrl());
		assertTrue(RoutedSettingsStore.dynamic(preferences).isLoginPending());
	}
}
