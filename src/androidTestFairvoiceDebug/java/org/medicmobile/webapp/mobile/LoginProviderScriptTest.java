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

	@Before public void setup() {
		Context context = ApplicationProvider.getApplicationContext();
		context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE).edit().clear().commit();
		scenario = ActivityScenario.launch(EmbeddedBrowserActivity.class);
	}

	@After public void cleanup() { scenario.close(); }

	private FairvoiceLoginCoordinator coordinator(String backendId) {
		Context context = ApplicationProvider.getApplicationContext();
		LoginRouting routing = LoginRouting.load(context);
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
			assertTrue(evaluate(coordinator.providerScript(false)).startsWith("\"missing:buttons="));
			assertEquals("\"missing\"", evaluate(coordinator.providerScript(true)));
			assertEquals("null", evaluate("window.chosen"));
		}
		page(button("  Login:  Fairvoice   SMS Cote  ", "") + button(name, "disabled"));
		assertEquals("\"rauthy\"", evaluate(coordinator.providerScript(false)));
		assertEquals("\"clicked\"", evaluate(coordinator.providerScript(true)));
	}

	@Test public void reportsProviderEligibilityWithoutPageText() throws Exception {
		FairvoiceLoginCoordinator coordinator = coordinator("cote");
		String name = "Login: Fairvoice SMS Cote";
		page(button("Login: Fairvoice SMS", "") + button(name, "disabled")
			+ button(name, "style='display:none'") + button(name, ""));
		assertEquals("\"rauthy\"", evaluate(coordinator.providerScript(false)));
		page(button("Login: Fairvoice SMS", "") + button(name, "disabled")
			+ button(name, "style='display:none'"));
		assertEquals("\"missing:buttons=3,exact=2,disabled=1,hidden=1,eligible=0," +
			"allButtons=3,frames=0,scripts=0,bodyChildren=3,providerTemplate=0,browserError=0,preformatted=0,rauthyTitle=0,networkError=none,ready=complete\"",
			evaluate(coordinator.providerScript(false)));
	}
}
