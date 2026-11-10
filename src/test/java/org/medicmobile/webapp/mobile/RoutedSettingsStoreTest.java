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
	@Test public void migratesAndRestoresOnlySelectedOrigin() throws Exception {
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

	@Test public void dynamicMigrationRequiresCompletedValidSelection() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		SharedPreferences prefs = context.getSharedPreferences("dynamic-session", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		LoginRouting routing = LoginRoutingTest.configuration();
		assertNull(RoutedSettingsStore.dynamic(prefs, routing));
		prefs.edit().putString("login-backend", "cote").putString("login-method", "automatic")
			.putBoolean("login-pending", true).commit();
		assertNull(RoutedSettingsStore.dynamic(prefs, routing));
		prefs.edit().putBoolean("login-pending", false).commit();
		RoutedSettingsStore migrated = RoutedSettingsStore.dynamic(prefs, routing);
		assertEquals("https://cote.fairvoice.net", migrated.getAppUrl());
		assertEquals(migrated.getAppUrl(), RoutedSettingsStore.dynamic(prefs, null).getAppUrl());
		String snapshot = prefs.getString("login-session-routing", null);
		assertEquals(snapshot, routing.toJson());
		assertEquals(snapshot, prefs.getString("login-session-routing", null));
		prefs.edit().putString("login-session-routing", "broken").commit();
		assertNull(RoutedSettingsStore.dynamic(prefs, routing));
		assertEquals("cote", prefs.getString("login-backend", null));
	}
}
