package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class RoutedSettingsStoreTest {
	@Test public void restoresOnlySelectedOrigin() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		SharedPreferences prefs = context.getSharedPreferences("routing-test", Context.MODE_PRIVATE);
		prefs.edit().clear().putString("last-url", "https://cht-staging.fairvoice.net/#/tasks")
			.putLong("last-url-time-ms", System.currentTimeMillis()).commit();
		LoginRouting routing = LoginRoutingTest.configuration();
		RoutedSettingsStore settings = new RoutedSettingsStore(prefs, routing);
		assertFalse(settings.hasSelection());
		assertNull(settings.getLastUrl());
		assertEquals(routing.manual.loginUrl(), settings.getUrlToLoad(null));
		settings.select(routing.backend("cote"), true);
		assertTrue(settings.isLoginPending());
		settings.markAuthenticated();
		settings.setLastUrl("https://cote.fairvoice.net/#/tasks");
		assertEquals("https://cote.fairvoice.net/#/tasks", new RoutedSettingsStore(prefs, routing).getLastUrl());
		settings.select(routing.backend("hredd"), true);
		assertNull(settings.getLastUrl());
		assertEquals("https://hredd.fairvoice.net", settings.getUrlToLoad(Uri.parse("https://cote.fairvoice.net/#/tasks")));
		settings.setLastUrl("https://auth.fairvoice.net/auth/v1/oidc/authorize?state=private");
		assertNull(settings.getLastUrl());
		settings.select(routing.manual, false);
		assertEquals("https://playstore.fairvoice.net", new RoutedSettingsStore(prefs, routing).getAppUrl());
		prefs.edit().putString("login-backend", "removed").commit();
		assertFalse(new RoutedSettingsStore(prefs, routing).hasSelection());
	}

	@Test public void dynamicRestoreRequiresValidSavedSnapshot() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		SharedPreferences prefs = context.getSharedPreferences("dynamic-session", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		assertNull(RoutedSettingsStore.dynamic(prefs));
		prefs.edit().putString("login-backend", "cote").putString("login-method", "automatic").commit();
		assertNull(RoutedSettingsStore.dynamic(prefs));
		assertFalse(prefs.contains("login-session-routing"));
		LoginRouting routing = LoginRoutingTest.configuration();
		RoutedSettingsStore settings = new RoutedSettingsStore(prefs, routing);
		settings.select(routing.backend("cote"), true);
		assertTrue(RoutedSettingsStore.dynamic(prefs).isLoginPending());
		settings.markAuthenticated();
		assertEquals("https://cote.fairvoice.net", RoutedSettingsStore.dynamic(prefs).getAppUrl());
		assertFalse(RoutedSettingsStore.dynamic(prefs).isLoginPending());
		prefs.edit().putString("login-session-routing", "broken").commit();
		assertNull(RoutedSettingsStore.dynamic(prefs));
		assertEquals("cote", prefs.getString("login-backend", null));
	}
}
