package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Executes the production scripts in a real WebView, without contacting an identity provider. */
@RunWith(AndroidJUnit4.class)
public class LoginProviderScriptTest {
	private ActivityScenario<EmbeddedBrowserActivity> scenario;
	private FairvoiceLoginCoordinator journey;

	@Before public void setup() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		android.content.SharedPreferences preferences = context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE);
		preferences.edit().clear().commit();
		RoutedSettingsStore saved = new RoutedSettingsStore(preferences, routing());
		saved.select(saved.routing.backend("cote"), true);
		saved.markAuthenticated(); // Open immediately; these fixtures do not depend on remote routing.
		scenario = ActivityScenario.launch(EmbeddedBrowserActivity.class);
		scenario.onActivity(activity -> {
			android.app.Fragment gate = activity.getFragmentManager().findFragmentByTag("routing-readiness");
			if (gate != null) {
				activity.getFragmentManager().beginTransaction().remove(gate).commit();
				activity.getFragmentManager().executePendingTransactions();
			}
		});
	}

	@After public void cleanup() {
		if (journey != null) { scenario.onActivity(activity -> journey.destroy()); }
		scenario.close();
	}

	private LoginRouting routing() throws java.io.IOException {
		LoginRouting routing;
		try (java.io.InputStream input = androidx.test.platform.app.InstrumentationRegistry
			.getInstrumentation().getContext().getAssets().open("fairvoice-login-routing-v1.json");
			java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
			byte[] buffer = new byte[4096];
			int count;
			while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); }
			routing = LoginRouting.parseJson(output.toString("UTF-8"));
		}
		return routing;
	}

	private FairvoiceLoginCoordinator coordinator(String backendId) throws java.io.IOException {
		Context context = ApplicationProvider.getApplicationContext();
		LoginRouting routing = routing();
		RoutedSettingsStore settings = new RoutedSettingsStore(
			context.getSharedPreferences("provider-script-test", Context.MODE_PRIVATE), routing);
		settings.select(routing.backend(backendId), true);
		return new FairvoiceLoginCoordinator(settings);
	}

	private void page(String buttons) throws Exception {
		CountDownLatch ready = new CountDownLatch(1);
		scenario.onActivity(activity -> {
			activity.findViewById(R.id.fairvoiceLoginOverlay).setVisibility(View.GONE);
			WebView view = activity.findViewById(R.id.wbvMain);
			view.setWebViewClient(new WebViewClient() {
				@Override public void onPageFinished(WebView webView, String url) { ready.countDown(); }
			});
			view.loadDataWithBaseURL("https://auth.fairvoice.net/", "<html><body>" + buttons + "</body></html>",
				"text/html", "UTF-8", null);
		});
		assertTrue(ready.await(10, TimeUnit.SECONDS));
	}

	private String evaluate(String script) throws Exception {
		CountDownLatch ready = new CountDownLatch(1);
		AtomicReference<String> result = new AtomicReference<>();
		scenario.onActivity(activity -> {
			WebView view = activity.findViewById(R.id.wbvMain);
			view.evaluateJavascript(script, value -> { result.set(value); ready.countDown(); });
		});
		assertTrue(ready.await(10, TimeUnit.SECONDS));
		return result.get();
	}

	private String button(String name, String attributes) {
		return "<button type='button' name='" + name + "' " + attributes +
			" onclick='window.chosen=this.name'>Login</button>";
	}

	@Test public void choosesExactConfiguredProviderAmongAllFairvoiceButtons() throws Exception {
		for (String id : new String[] { "cote", "hredd" }) {
			String label = "Fairvoice SMS " + ("cote".equals(id) ? "Cote" : "HREDD");
			page(button("Login: Fairvoice SMS", "") + button("Login: Fairvoice SMS Cote", "") +
				button("Login: Fairvoice SMS HREDD", ""));
			FairvoiceLoginCoordinator coordinator = coordinator(id);
			assertEquals("\"rauthy\"", evaluate(coordinator.providerScript(false)));
			assertEquals("\"clicked\"", evaluate(coordinator.providerScript(true)));
			assertEquals("\"Login: " + label + "\"", evaluate("window.chosen"));
		}
	}

	@Test public void rejectsAbsentAmbiguousHiddenAndDisabledProviders() throws Exception {
		FairvoiceLoginCoordinator coordinator = coordinator("cote");
		String name = "Login: Fairvoice SMS Cote";
		for (String buttons : new String[] {
			button("Login: Fairvoice SMS HREDD", ""),
			button(name, "") + button(name, ""),
			button(name, "disabled"), button(name, "style='display:none'"),
			button(name, "style='visibility:hidden'"), button(name, "style='opacity:0'")
		}) {
			page(buttons);
			assertEquals("\"missing\"", evaluate(coordinator.providerScript(false)));
			assertEquals("\"missing\"", evaluate(coordinator.providerScript(true)));
			assertEquals("null", evaluate("window.chosen"));
		}
		page(button("  Login:  Fairvoice   SMS Cote  ", "") + button(name, "disabled"));
		assertEquals("\"rauthy\"", evaluate(coordinator.providerScript(false)));
		assertEquals("\"clicked\"", evaluate(coordinator.providerScript(true)));
	}
	private void startJourney() throws Exception {
		journey = coordinator("cote");
		scenario.onActivity(activity -> {
			WebView view = activity.findViewById(R.id.wbvMain);
			view.stopLoading();
			journey.setPhoneFormListener(new FairvoicePhoneNumberFlow(activity, journey));
			new FairvoiceLoginOverlay(activity, view, journey);
			journey.setBackendNavigationListener(() -> view.setWebViewClient(
				new UrlHandler(activity, journey.settings(), journey) {
					@Override public android.webkit.WebResourceResponse shouldInterceptRequest(
						WebView webView, android.webkit.WebResourceRequest request) {
						String path = request.getUrl().getPath();
						boolean wrong = "/sms-idp/login/verify".equals(path);
						String html = fixture(path);
						return new android.webkit.WebResourceResponse("text/html", "UTF-8", wrong ? 401 : 200,
							wrong ? "Unauthorized" : "OK", java.util.Collections.emptyMap(),
							new java.io.ByteArrayInputStream(html.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
					}
				}));
			journey.initialize(view);
			assertEquals(View.VISIBLE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
			assertEquals("Send code", ((android.widget.Button) activity.findViewById(R.id.fairvoiceLoginAutomatic)).getText().toString());
			((android.widget.EditText) activity.findViewById(R.id.fairvoicePhoneNumber)).setText("+2250701234567");
			activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick();
			activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick();
		});
		awaitScript("document.querySelector('input[name=otp]')?'code':''", "\"code\"");
		awaitState(FairvoiceLoginCoordinator.State.AWAITING_SMS);
	}

	private String fixture(String path) {
		String body;
		if ("/medic/login".equals(path)) {
			body = "<form id='form' action='/medic/login'><input id='user' name='user'>" +
				"<button id='login-sso' type='button' onclick=\"location.href='https://auth.fairvoice.net/auth/v1/oidc/authorize'\">SSO</button></form>";
		} else if ("/auth/v1/oidc/authorize".equals(path)) {
			body = "<button type='button' name='Login: Fairvoice SMS Cote' " +
				"onclick=\"location.href='https://users-cote.fairvoice.net/sms-idp/authorize'\">SMS</button>";
		} else if ("/sms-idp/authorize".equals(path)) {
			body = "<form action='/sms-idp/login/start' onsubmit=\"event.preventDefault();location.href='/sms-idp/login/start'\">" +
				"<input name='identity'><button type='submit'>Send code</button></form>";
		} else if ("/sms-idp/login/start".equals(path) || "/sms-idp/login/verify".equals(path)) {
			String destination = path.endsWith("verify") ? "https://cote.fairvoice.net/" : "/sms-idp/login/verify";
			body = (path.endsWith("verify") ? "<p class='error'>The code was not accepted.</p>" : "") +
				"<form action='/sms-idp/login/verify' onsubmit=\"event.preventDefault();location.href='" + destination + "'\">" +
				"<input name='otp'><button type='submit'>Sign in</button></form>";
		} else if ("/".equals(path)) {
			body = "<app-root><div class='app-root bootstrapped'>Signed in</div></app-root>";
		} else { body = "Unexpected fixture path"; }
		return "<!doctype html><html><body>" + body + "</body></html>";
	}

	private void awaitScript(String script, String expected) throws Exception {
		long deadline = android.os.SystemClock.elapsedRealtime() + 10_000;
		do {
			if (expected.equals(evaluate(script))) { return; }
			android.os.SystemClock.sleep(50);
		} while (android.os.SystemClock.elapsedRealtime() < deadline);
		assertEquals(expected, evaluate(script));
	}

	@Test public void phoneFirstJourneyKeepsWrongCodeFormAndCompletesAfterTypedCorrection() throws Exception {
		startJourney();
		scenario.onActivity(activity -> journey.onSmsUnavailable(journey.getAttemptId(), null));
		assertEquals("\"submitted\"", evaluate("(function(){var f=document.querySelector('form');f.otp.value='000000';f.querySelector('button').click();return 'submitted'})()"));
		awaitScript("document.querySelector('p.error')?'error':''", "\"error\"");
		awaitMode(FairvoiceLoginCoordinator.Mode.PROVIDER);
		scenario.onActivity(activity -> {
			assertEquals("cote", journey.settings().selected().id);
			assertTrue(journey.settings().isLoginPending());
			assertEquals(View.GONE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
		});
		evaluate("(function(){var f=document.querySelector('form');f.otp.value='123456';f.querySelector('button').click()})()");
		awaitScript("document.querySelector('app-root')?'complete':''", "\"complete\"");
		awaitState(FairvoiceLoginCoordinator.State.COMPLETE);
		scenario.onActivity(activity -> {
			assertEquals(FairvoiceLoginCoordinator.State.COMPLETE, journey.getState());
			org.junit.Assert.assertFalse(journey.settings().isLoginPending());
			assertEquals("cote", journey.settings().selected().id);
		});
	}

	@Test public void automaticCodeUsesTheSameProviderForm() throws Exception {
		startJourney();
		scenario.onActivity(activity -> {
			journey.onCodeAvailable(journey.getNavigationId(), journey.getAttemptId());
			assertTrue(journey.submitCode(activity.findViewById(R.id.wbvMain), "000000"));
		});
		awaitScript("document.querySelector('p.error')?'error':''", "\"error\"");
		awaitMode(FairvoiceLoginCoordinator.Mode.PROVIDER);
		scenario.onActivity(activity -> assertEquals("cote", journey.settings().selected().id));
	}

	private void awaitState(FairvoiceLoginCoordinator.State expected) {
		long deadline = android.os.SystemClock.elapsedRealtime() + 10_000;
		AtomicReference<FairvoiceLoginCoordinator.State> actual = new AtomicReference<>();
		do {
			scenario.onActivity(activity -> actual.set(journey.getState()));
			if (actual.get() == expected) { return; }
			android.os.SystemClock.sleep(50);
		} while (android.os.SystemClock.elapsedRealtime() < deadline);
		assertEquals(expected, actual.get());
	}

	private void awaitMode(FairvoiceLoginCoordinator.Mode expected) {
		long deadline = android.os.SystemClock.elapsedRealtime() + 10_000;
		AtomicReference<FairvoiceLoginCoordinator.Mode> actual = new AtomicReference<>();
		do {
			scenario.onActivity(activity -> actual.set(journey.getMode()));
			if (actual.get() == expected) { return; }
			android.os.SystemClock.sleep(50);
		} while (android.os.SystemClock.elapsedRealtime() < deadline);
		assertEquals(expected, actual.get());
	}

}
