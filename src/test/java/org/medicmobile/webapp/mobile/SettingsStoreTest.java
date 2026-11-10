package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;

import androidx.test.core.app.ApplicationProvider;
import android.net.Uri;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockSettings;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class SettingsStoreTest {

	private SharedPreferences sharedPreferences;
	private SettingsStore settingsStore;
	private static final String APP_URL = "https://project-abc.medic.org";

	@Before
	public void setup() {
		sharedPreferences = mock(SharedPreferences.class);

		MockSettings mockSettings = withSettings()
			.useConstructor(sharedPreferences)
			.defaultAnswer(CALLS_REAL_METHODS);

		settingsStore = mock(SettingsStore.class, mockSettings);
		when(settingsStore.getAppUrl()).thenReturn(APP_URL);
	}

	@Test
	public void emptyEndpointPreservesUnbrandedStartupWithAndWithoutSavedServer() {
		assertNonRoutingStartup("", null, true, SettingsDialogActivity.class);
		assertNonRoutingStartup("", "https://configured.example", true, EmbeddedBrowserActivity.class);
	}

	@Test
	public void emptyEndpointPreservesBrandedStartup() {
		assertNonRoutingStartup("brand.example", null, false, EmbeddedBrowserActivity.class);
	}

	private void assertNonRoutingStartup(String host, String savedUrl, boolean configurable, Class<?> destination) {
		Context context = ApplicationProvider.getApplicationContext();
		SharedPreferences preferences = context.getSharedPreferences("non-routing-startup", Context.MODE_PRIVATE);
		preferences.edit().clear().putString("app-url", savedUrl).commit();
		Activity activity = mock(Activity.class);
		Resources resources = mock(Resources.class);
		when(activity.getString(R.string.login_routing_url)).thenReturn("");
		when(activity.getResources()).thenReturn(resources);
		when(activity.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE)).thenReturn(preferences);
		when(resources.getString(R.string.app_host)).thenReturn(host);
		when(resources.getString(R.string.scheme)).thenReturn("https");
		when(resources.getBoolean(R.bool.allowCustomHosts)).thenReturn(true);
		try (org.mockito.MockedStatic<LoginRouting> routing = org.mockito.Mockito.mockStatic(LoginRouting.class);
			org.mockito.MockedStatic<LoginRoutingRepository> repository = org.mockito.Mockito.mockStatic(LoginRoutingRepository.class)) {
			// The upstream unbranded and ordinary branded resources have empty routing XML.
			routing.when(() -> LoginRouting.load(activity)).thenReturn(null);
			SettingsStore store = SettingsStore.in(activity);
			assertEquals(configurable, store.allowsConfiguration());
			assertFalse(store.isRoutingUnavailable());
			assertEquals(configurable ? savedUrl : "https://" + host, store.getAppUrl());
			Utils.startAppActivityChain(activity);
			org.mockito.ArgumentCaptor<Intent> intent = org.mockito.ArgumentCaptor.forClass(Intent.class);
			org.mockito.Mockito.verify(activity).startActivity(intent.capture());
			assertEquals(destination.getName(), intent.getValue().getComponent().getClassName());
			assertEquals(savedUrl, preferences.getString("app-url", null));
			repository.verifyNoInteractions();
		}
	}

	@Test
	public void getUrlToLoad_withValidUrl_returnsUrlString() {
		Uri uri = Uri.parse("https://project-zxy.medic.org");

		assertEquals("https://project-zxy.medic.org", settingsStore.getUrlToLoad(uri));
	}

	@Test
	public void getUrlToLoad_withInvalidUrl_returnsAppUrlString() {
		assertEquals(APP_URL, settingsStore.getUrlToLoad(null));
	}

	@Test
	public void isRootUrl_withAppUrl_returnsTrue() {
		assertTrue(settingsStore.isRootUrl(APP_URL));
	}

	@Test
	public void isRootUrl_withAppUrlEndingInSlash_returnsTrue() {
		assertTrue(settingsStore.isRootUrl(APP_URL + "/"));
	}

	@Test
	public void isRootUrl_withOtherUrl_returnsFalse() {
		assertFalse(settingsStore.isRootUrl("https://project.health-ministry.org"));
	}

	@Test
	public void isRootUrl_withNullUrl_returnsFalse() {
		assertFalse(settingsStore.isRootUrl(null));
	}

	@Test
	public void get_withPrefSet_returnsValue() {
		when(sharedPreferences.getString("a_setting", null)).thenReturn("a_value");

		assertEquals("a_value", settingsStore.get("a_setting"));
	}

	@Test
	public void get_withNoPrefSet_returnsNull() {
		when(sharedPreferences.getString("a_setting", null)).thenReturn(null);

		assertNull(settingsStore.get("a_setting"));
	}

	@Test
	public void getLastUrl_withLastUrlTime_returnsLastUrl() {
		when(sharedPreferences.getLong("last-url-time-ms", 0)).thenReturn(System.currentTimeMillis());
		when(sharedPreferences.getString("last-url", null)).thenReturn("https://project-abc.medic.org/#messages");

		assertEquals("https://project-abc.medic.org/#messages", settingsStore.getLastUrl());
	}

	@Test
	public void getLastUrl_withTooOldLastUrlTime_returnsNull() {
		when(sharedPreferences.getLong("last-url-time-ms", 0)).thenReturn(60L);

		assertNull(settingsStore.getLastUrl());
	}
}
