package org.medicmobile.webapp.mobile;

import static android.app.Activity.RESULT_CANCELED;
import static android.app.Activity.RESULT_OK;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;
import static org.junit.Assert.assertTrue;
import static org.medicmobile.webapp.mobile.EmbeddedBrowserActivity.RequestCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.view.View;
import android.webkit.GeolocationPermissions;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.TextView;

import java.util.Map;
import java.lang.reflect.Method;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.espresso.intent.Intents;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.work.Configuration;
import androidx.work.testing.WorkManagerTestInitHelper;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.RuleChain;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.junit.runners.model.Statement;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowWebView;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

@RunWith(RobolectricTestRunner.class)
public class EmbeddedBrowserActivityTest {

	private final ActivityScenarioRule<EmbeddedBrowserActivity> scenarioRule = new ActivityScenarioRule<>(EmbeddedBrowserActivity.class);

	public static class WorkManagerInitRule implements TestRule {
		@Override
		public Statement apply(Statement base, Description description) {
			return new Statement() {
				@Override
				public void evaluate() throws Throwable {
					Application context = ApplicationProvider.getApplicationContext();
					// Initialize WorkManager for testing
					Configuration config = new Configuration.Builder().build();
					WorkManagerTestInitHelper.initializeTestWorkManager(context, config);
					base.evaluate();
				}
			};
		}
	}

	public static class RoutingInitRule implements TestRule {
		@Override
		public Statement apply(Statement base, Description description) {
			return new Statement() {
				@Override
				public void evaluate() throws Throwable {
					Context context = ApplicationProvider.getApplicationContext();
					SharedPreferences preferences = context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE);
					preferences.edit().clear().commit();
					String endpoint = context.getString(R.string.login_routing_url);
					LoginRoutingFetcher.Document document = new LoginRoutingFetcher.Document(endpoint,
						LoginRoutingTest.configuration().toJson(), null);
					LoginRoutingRepository repository = mock(LoginRoutingRepository.class);
					when(repository.readLocal(endpoint)).thenReturn(LoginRoutingRepository.Result.valid(document));
					when(repository.refresh(eq(endpoint), any())).thenAnswer(invocation -> {
						LoginRoutingRepository.Subscription subscription = new LoginRoutingRepository.Subscription(invocation.getArgument(1));
						new Handler(Looper.getMainLooper()).post(() -> subscription.deliver(LoginRoutingRepository.Result.valid(document)));
						return subscription;
					});
					try (MockedStatic<LoginRoutingRepository> mocked = mockStatic(LoginRoutingRepository.class)) {
						mocked.when(() -> LoginRoutingRepository.in(any())).thenReturn(repository);
						base.evaluate();
					} finally {
						preferences.edit().clear().commit();
					}
				}
			};
		}
	}

	@Rule
	public TestRule ruleChain = RuleChain.outerRule(new WorkManagerInitRule())
		.around(new RoutingInitRule()).around(scenarioRule);

	@Test
	public void persistsCookiesWhenBrowserStops() {
		CookieManager cookies = mock(CookieManager.class);
		try (MockedStatic<CookieManager> managers = mockStatic(CookieManager.class)) {
			managers.when(CookieManager::getInstance).thenReturn(cookies);
			scenarioRule.getScenario().moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
			verify(cookies).flush();
		}
	}

	@Implements(WebView.class)
	public static class GeolocationCheckingWebView extends ShadowWebView {
		private WebSettings trackedSettings;

		@Override
		@Implementation
		protected WebSettings getSettings() {
			if (trackedSettings == null) {
				trackedSettings = spy(super.getSettings());
			}
			return trackedSettings;
		}

		private void verifyGeolocationDisabled() {
			verify(getSettings()).setGeolocationEnabled(false);
			verify(getSettings(), never()).setGeolocationEnabled(true);
		}

		@Override
		@Implementation
		protected void loadUrl(String url) {
			verifyGeolocationDisabled();
			super.loadUrl(url);
		}

		@Override
		@Implementation
		protected void loadUrl(String url, Map<String, String> additionalHttpHeaders) {
			verifyGeolocationDisabled();
			super.loadUrl(url, additionalHttpHeaders);
		}
	}

	@Test
	@Config(shadows = GeolocationCheckingWebView.class)
	public void geolocationIsDisabledBeforeNavigation() {
		scenarioRule.getScenario().onActivity(activity -> {
			WebView webView = activity.findViewById(R.id.wbvMain);
			verify(webView.getSettings()).setGeolocationEnabled(false);
			Intent originalIntent = activity.getIntent();
			try {
				activity.onNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")));
				verify(webView.getSettings(), never()).setGeolocationEnabled(true);
			} finally {
				activity.setIntent(originalIntent);
			}
		});
	}

	@Test
	public void geolocationPromptDeniesWithoutRememberingDecision() {
		scenarioRule.getScenario().onActivity(activity -> {
			WebView webView = activity.findViewById(R.id.wbvMain);
			GeolocationPermissions.Callback callback = mock(GeolocationPermissions.Callback.class);
			String origin = "https://example.com";
			shadowOf(webView).getWebChromeClient().onGeolocationPermissionsShowPrompt(origin, callback);
			verify(callback).invoke(origin, false, false);
		});
	}

	@Test
	public void locationPermissionMethodIsAbsentFromJavascriptBridge() {
		for (Method method : MedicAndroidJavascript.class.getMethods()) {
			assertFalse("Location permission method must not be exposed", "getLocationPermissions".equals(method.getName()));
		}
	}

	@Test
	public void remainingRequestCodesKeepTheirValues() {
		assertFalse(RequestCode.valueOf(100).isPresent());
		assertEquals(101, RequestCode.ACCESS_STORAGE_PERMISSION.getCode());
		assertEquals(102, RequestCode.ACCESS_SEND_SMS_PERMISSION.getCode());
		assertEquals(103, RequestCode.CHT_EXTERNAL_APP_ACTIVITY.getCode());
		assertEquals(104, RequestCode.GRAB_MRDT_PHOTO_ACTIVITY.getCode());
		assertEquals(105, RequestCode.FILE_PICKER_ACTIVITY.getCode());
	}

	@Test
	public void isMigrationRunning_returnsFlagCorrectly() {
		scenarioRule
			.getScenario()
			.onActivity(embeddedBrowserActivity -> {
				embeddedBrowserActivity.setMigrationRunning(true);
				assertTrue(embeddedBrowserActivity.isMigrationRunning());

				embeddedBrowserActivity.setMigrationRunning(false);
				assertFalse(embeddedBrowserActivity.isMigrationRunning());
			});
	}

	@Test
	public void processStoragePermissionResult_withResponseIntent_resumeCHTExternalApp(){
		try(MockedStatic<MedicLog> medicLogMock = mockStatic(MedicLog.class)) {
			scenarioRule
				.getScenario()
				.onActivity(embeddedBrowserActivity -> {
					Intents.init();

					//> GIVEN
					Intent responseIntent = mock(Intent.class);
					when(responseIntent.getStringExtra(RequestStoragePermissionActivity.TRIGGER_CLASS))
						.thenReturn(ChtExternalAppHandler.class.getName());

					//> WHEN
					embeddedBrowserActivity.startActivityForResult(new Intent(), RequestCode.ACCESS_STORAGE_PERMISSION.getCode());

					//> THEN
					ShadowActivity shadowActivity = shadowOf(embeddedBrowserActivity);
					Intent requestIntent = shadowActivity.peekNextStartedActivityForResult().intent;

					shadowActivity.receiveResult(requestIntent, RESULT_CANCELED, responseIntent);
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: Resuming ChtExternalAppHandler activity. Trigger:%s"),
						eq(ChtExternalAppHandler.class.getName())
					));
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: No handling for trigger: %s, requestCode:"),
						eq(null),
						eq(RequestCode.ACCESS_STORAGE_PERMISSION.name())
					), never());

					Intents.release();
				});
		}
	}

	@Test
	public void processStoragePermissionResult_withResponseIntent_resumeFilePickerHander(){
		try(MockedStatic<MedicLog> medicLogMock = mockStatic(MedicLog.class)) {
			scenarioRule
				.getScenario()
				.onActivity(embeddedBrowserActivity -> {
					Intents.init();

					//> GIVEN
					Intent responseIntent = mock(Intent.class);
					when(responseIntent.getStringExtra(RequestStoragePermissionActivity.TRIGGER_CLASS))
						.thenReturn(FilePickerHandler.class.getName());

					//> WHEN
					embeddedBrowserActivity.startActivityForResult(new Intent(), RequestCode.ACCESS_STORAGE_PERMISSION.getCode());

					//> THEN
					ShadowActivity shadowActivity = shadowOf(embeddedBrowserActivity);
					Intent requestIntent = shadowActivity.peekNextStartedActivityForResult().intent;

					shadowActivity.receiveResult(requestIntent, RESULT_CANCELED, responseIntent);
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: Resuming FilePickerHandler process. Trigger:%s"),
						eq(FilePickerHandler.class.getName())
					));
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: No handling for trigger: %s, requestCode:"),
						eq(null),
						eq(RequestCode.ACCESS_STORAGE_PERMISSION.name())
					), never());

					Intents.release();
				});
		}
	}

	@Test
	public void processStoragePermissionResult_withoutResponseIntent_doesntResumeProcess(){
		try(MockedStatic<MedicLog> medicLogMock = mockStatic(MedicLog.class)) {
			scenarioRule
				.getScenario()
				.onActivity(embeddedBrowserActivity -> {
					Intents.init();

					//> WHEN
					embeddedBrowserActivity.startActivityForResult(new Intent(), RequestCode.ACCESS_STORAGE_PERMISSION.getCode());

					//> THEN
					ShadowActivity shadowActivity = shadowOf(embeddedBrowserActivity);
					Intent requestIntent = shadowActivity.peekNextStartedActivityForResult().intent;

					shadowActivity.receiveResult(requestIntent, RESULT_CANCELED, null);
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: Resuming FilePickerHandler process. Trigger:%s"),
						eq(FilePickerHandler.class.getName())
					), never());
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: Resuming ChtExternalAppHandler activity. Trigger:%s"),
						eq(ChtExternalAppHandler.class.getName())
					), never());
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("EmbeddedBrowserActivity :: No handling for trigger: %s, requestCode: %s"),
						eq(null),
						eq(RequestCode.ACCESS_STORAGE_PERMISSION.name())
					));

					Intents.release();
				});
		}
	}

	@Test
	public void onActivityResult_unknownRequestCode_logRequestCode(){
		try(MockedStatic<MedicLog> medicLogMock = mockStatic(MedicLog.class)) {
			scenarioRule
				.getScenario()
				.onActivity(embeddedBrowserActivity -> {
					Intents.init();

					//> WHEN
					embeddedBrowserActivity.startActivityForResult(new Intent(), 123456789);

					//> THEN
					ShadowActivity shadowActivity = shadowOf(embeddedBrowserActivity);
					Intent requestIntent = shadowActivity.peekNextStartedActivityForResult().intent;

					shadowActivity.receiveResult(requestIntent, RESULT_OK, new Intent());
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("onActivityResult() :: requestCode=%s, resultCode=%s"),
						any(),
						any()
					), never());
					medicLogMock.verify(() -> MedicLog.trace(
						eq(embeddedBrowserActivity),
						eq("onActivityResult() :: no handling for requestCode=%s"),
						eq(123456789)
					));

					Intents.release();
				});
		}
	}

	@Test
	public void onNewIntent() throws Exception {
		String url = "https://example.com";
		String manualUrl = LoginRoutingTest.configuration().manual.loginUrl();
		Intent intent = spy(new Intent(ApplicationProvider.getApplicationContext(), EmbeddedBrowserActivity.class)
			.setData(Uri.parse(url)));
		try(MockedStatic<MedicLog> medicLogMock = mockStatic(MedicLog.class)) {
			scenarioRule
				.getScenario()
				.onActivity(embeddedBrowserActivity -> {
					Intent originalIntent = embeddedBrowserActivity.getIntent();
					try {
						embeddedBrowserActivity.onNewIntent(intent);

						verify(intent, times(1)).getData();
						String expected = manualUrl;
						medicLogMock.verify(() -> MedicLog.trace(
							eq(embeddedBrowserActivity),
							eq("Pointing browser to: %s"),
							eq(expected)
						));
					} finally {
						// ActivityScenario matches lifecycle callbacks to its launch intent.
						embeddedBrowserActivity.setIntent(originalIntent);
					}
				});
		}
	}
	@Test
	public void warmNotificationTapDoesNotNavigateAsAnAppLink() {
		Intent tap = spy(new Intent(FairvoiceMessagingService.OPEN_CONVERSATION, Uri.parse("https://example.com")));
		scenarioRule.getScenario().onActivity(activity -> {
			Intent original = activity.getIntent();
			try {
				activity.onNewIntent(tap);
				verify(tap, never()).getData();
			} finally {
				activity.setIntent(original);
			}
		});
	}

	@Test
	public void incomingMessageBannerDoesNotTakeFocusOrNavigate() {
		scenarioRule.getScenario().onActivity(activity -> {
			WebView webView = activity.findViewById(R.id.wbvMain);
			String route = "https://fairvoice.example/medic/#/reports/add";
			webView.loadUrl(route);
			View focused = activity.getCurrentFocus();

			activity.showIncomingMessage("Alice");

			TextView banner = activity.findViewById(R.id.incomingMessageBanner);
			assertEquals(View.VISIBLE, banner.getVisibility());
			assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, banner.getAccessibilityLiveRegion());
			assertEquals("New message from Alice", banner.getText().toString());
			assertFalse(banner.isFocusable());
			assertFalse(banner.isClickable());
			assertEquals(focused, activity.getCurrentFocus());
			assertEquals(route, shadowOf(webView).getLastLoadedUrl());
		});
	}

	@Test
	public void freshInstallShowsPhoneEntryOnlyWhenRoutingIsConfigured() {
		scenarioRule.getScenario().onActivity(activity ->
			assertEquals(activity.getString(R.string.login_routing_url).isEmpty() ? View.GONE : View.VISIBLE,
				activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility()));
	}

	@Test
	public void backFromPhoneEntryResetsInsteadOfSelectingManualServer() {
		assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		scenarioRule.getScenario().onActivity(activity -> {
			WebView webView = activity.findViewById(R.id.wbvMain);
			assertEquals(null, webView.getUrl());
			assertEquals(View.VISIBLE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
			try (MockedStatic<FairvoiceLoginReset> reset = mockStatic(FairvoiceLoginReset.class)) {
				activity.onBackPressed();
				reset.verify(() -> FairvoiceLoginReset.restart(webView));
			}
			RoutedSettingsStore settings = RoutedSettingsStore.dynamic(activity.getSharedPreferences(
				SettingsStore.class.getName(), Context.MODE_PRIVATE));
			assertEquals(null, settings);
		});
	}

	@Test
	public void recreationReturnsToPhoneEntryWithoutRestoringAuthenticationTransaction() {
		assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		scenarioRule.getScenario().onActivity(activity -> {
			WebView webView = activity.findViewById(R.id.wbvMain);
			assertEquals(null, webView.getUrl());
			assertEquals(View.VISIBLE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
		});
		scenarioRule.getScenario().recreate();
		scenarioRule.getScenario().onActivity(activity ->
			assertEquals(activity.getString(R.string.login_routing_url).isEmpty() ? View.GONE : View.VISIBLE,
				activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility()));
	}

	@Test public void interruptedPhoneLoginAfterRotationRequiresExplicitResubmission() {
		assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		scenarioRule.getScenario().onActivity(activity -> {
			android.widget.EditText number = activity.findViewById(R.id.fairvoicePhoneNumber);
			number.setText("+919876543210");
			activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick();
			assertEquals("https://hredd.fairvoice.net/medic/login",
				shadowOf((WebView) activity.findViewById(R.id.wbvMain)).getLastLoadedUrl());
		});
		scenarioRule.getScenario().recreate();
		scenarioRule.getScenario().onActivity(activity -> {
			assertEquals(View.VISIBLE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
			WebView view = activity.findViewById(R.id.wbvMain);
			assertEquals(null, shadowOf(view).getLastLoadedUrl());
			android.widget.EditText number = activity.findViewById(R.id.fairvoicePhoneNumber);
			number.setText("+2250701234567");
			activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick();
			assertEquals("https://cote.fairvoice.net/medic/login", shadowOf(view).getLastLoadedUrl());
		});
	}

	@Test public void completedSessionReopensWithoutPhoneEntryEvenWhenLoadingFailsOffline() {
		assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		scenarioRule.getScenario().onActivity(activity -> {
			try {
				SharedPreferences prefs = activity.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE);
				RoutedSettingsStore saved = new RoutedSettingsStore(prefs, LoginRoutingTest.configuration());
				saved.select(saved.routing.backend("hredd"), true);
				saved.markAuthenticated();
			} catch (Exception exception) { throw new AssertionError(exception); }
		});
		scenarioRule.getScenario().recreate();
		scenarioRule.getScenario().onActivity(activity -> {
			WebView view = activity.findViewById(R.id.wbvMain);
			String url = shadowOf(view).getLastLoadedUrl();
			assertEquals("https://hredd.fairvoice.net", url);
			android.webkit.WebViewClient client = shadowOf(view).getWebViewClient();
			client.onPageStarted(view, url, null);
			client.onReceivedError(view, android.webkit.WebViewClient.ERROR_HOST_LOOKUP, "offline", url);
			assertEquals(View.GONE, activity.findViewById(R.id.fairvoiceLoginOverlay).getVisibility());
			RoutedSettingsStore saved = RoutedSettingsStore.dynamic(activity.getSharedPreferences(
				SettingsStore.class.getName(), Context.MODE_PRIVATE));
			assertFalse(saved.isLoginPending());
			assertEquals("hredd", saved.selected().id);
		});
	}

	@Test public void selectingBackendKeepsBridgeDisabledOnExistingProviderDocument() {
		assumeTrue("fairvoice".equals(BuildConfig.FLAVOR));
		scenarioRule.getScenario().onActivity(activity -> {
			WebView view = activity.findViewById(R.id.wbvMain);
			String provider = "https://users-cote.fairvoice.net/sms-idp/login/verify";
			view.loadUrl(provider);
			shadowOf(view).getWebViewClient().onPageStarted(view, provider, null);
			assertEquals(null, shadowOf(view).getJavascriptInterface("medicmobile_android"));
			((android.widget.EditText) activity.findViewById(R.id.fairvoicePhoneNumber)).setText("+919876543210");
			activity.findViewById(R.id.fairvoiceLoginAutomatic).performClick();
			assertEquals(null, shadowOf(view).getJavascriptInterface("medicmobile_android"));
			shadowOf(view).getWebViewClient().onPageStarted(view, "https://hredd.fairvoice.net/medic/login", null);
			assertTrue(shadowOf(view).getJavascriptInterface("medicmobile_android") != null);
		});
	}

}
