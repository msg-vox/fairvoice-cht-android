package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceError;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import androidx.browser.customtabs.CustomTabsIntent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedConstruction;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class UrlHandlerTest {
	private static final String APP_URL = "https://project-abc.medic.org";
	private EmbeddedBrowserActivity parentActivity;
	private SettingsStore settingsStore;
	private WebView webView;
	private WebResourceRequest webResourceRequest;
	private Context context;
	private UrlHandler handler;

	@Before
	public void setup() {
		parentActivity = mock(EmbeddedBrowserActivity.class);
		settingsStore = mock(SettingsStore.class);
		when(settingsStore.getAppUrl()).thenReturn(APP_URL);
		webView = mock(WebView.class);
		context = mock(Context.class);
		when(webView.getContext()).thenReturn(context);
		doNothing().when(context).startActivity(any());
		webResourceRequest = mock(WebResourceRequest.class);

		handler = new UrlHandler(parentActivity, settingsStore, false);
	}

	@Test
	public void onPageFinished_addsSurveyScrollSpaceOnlyForAppPages() {
		handler.onPageFinished(webView, APP_URL + "/reports/add");
		verify(webView).evaluateJavascript(contains(".enketo { padding-bottom: 96px"), isNull());

		handler.onPageFinished(webView, "https://example.org/login");
		verify(webView, times(1)).evaluateJavascript(any(), isNull());
	}

	@Test
	public void shouldOverrideUrlLoading_withAppUrlSubPath() {
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse(APP_URL + "/some-sub-path"));

		boolean result = handler.shouldOverrideUrlLoading(webView, webResourceRequest);

		assertFalse(result);
		verify(settingsStore, atLeastOnce()).getAppUrl();
		verify(webResourceRequest).getUrl();
		verify(webView, times(0)).getContext();
		verify(context, times(0)).startActivity(any());
	}

	@Test
	public void shouldOverrideUrlLoading_withExternalUrl() {
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("some-external-url.com"));

		boolean result = handler.shouldOverrideUrlLoading(webView, webResourceRequest);

		assertTrue(result);
		verify(settingsStore, atLeastOnce()).getAppUrl();
		verify(webResourceRequest).getUrl();
		verify(webView).getContext();
		verify(context).startActivity(any());
	}

	@Test
	public void shouldOverrideUrlLoading_withExternalOidcProviderUrl() {
		CustomTabsIntent intent = mock(CustomTabsIntent.class);
		Uri expectedUri = Uri.parse("some-external-url.com?redirect_uri=" + Uri.encode(APP_URL + "/medic/login/oidc"));
		try (MockedConstruction<CustomTabsIntent.Builder> mocked = mockConstruction(
			CustomTabsIntent.Builder.class,
			(mock, context) -> when(mock.build()).thenReturn(intent)
		)) {
			doNothing().when(intent).launchUrl(any(), any());
			when(webResourceRequest.getUrl()).thenReturn(expectedUri);

			boolean result = handler.shouldOverrideUrlLoading(webView, webResourceRequest);

			assertTrue(result);
			verify(settingsStore, atLeastOnce()).getAppUrl();
			verify(webResourceRequest).getUrl();
			verify(webView, times(0)).getContext();
			verify(context, times(0)).startActivity(any());
			assertEquals(1, mocked.constructed().size());
			verify(mocked.constructed().get(0), times(1)).build();
			verify(intent, times(1)).launchUrl(parentActivity, expectedUri);
		}
	}

	@Test
	public void shouldKeepFairvoiceOidcInWebViewWithoutExposingNativeBridge() throws Exception {
		RoutedSettingsStore routed = LoginRoutingTest.settings();
		routed.select(routed.routing.backend("cote"), true);
		handler = new UrlHandler(parentActivity, routed, true);
		Uri rauthy = Uri.parse("https://auth.fairvoice.net/auth/v1/oidc/authorize?redirect_uri=" +
			Uri.encode("https://cote.fairvoice.net" + "/medic/login/oidc"));
		when(webResourceRequest.getUrl()).thenReturn(rauthy);

		assertFalse(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		verify(parentActivity).setNativeBridgeEnabled(false);

		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("https://users-cote.fairvoice.net/login"));
		assertFalse(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		verify(parentActivity, times(2)).setNativeBridgeEnabled(false);

		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("https://cote.fairvoice.net" + "/medic/login/oidc?code=dummy"));
		assertFalse(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		verify(parentActivity).setNativeBridgeEnabled(true);
		verify(context, times(0)).startActivity(any());
	}

	@Test
	public void shouldNotStartFairvoiceOidcFromSmsIdpAlone() {
		handler = new UrlHandler(parentActivity, settingsStore, true);
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("https://users-cote.fairvoice.net/login"));

		assertTrue(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		verify(parentActivity, times(0)).setNativeBridgeEnabled(false);
		verify(context).startActivity(any());
	}

	@Test
	public void shouldOverrideUrlLoading_withNullUrl() {
		when(webResourceRequest.getUrl()).thenReturn(null);

		boolean result = handler.shouldOverrideUrlLoading(webView, webResourceRequest);

		assertTrue(result);
		verify(settingsStore, atLeastOnce()).getAppUrl();
		verify(webResourceRequest).getUrl();
		verify(webView).getContext();
		verify(context).startActivity(any());
	}

	@Test
	public void forwardsNavigationEventsToFairvoiceCoordinator() {
		FairvoiceLoginCoordinator coordinator = mock(FairvoiceLoginCoordinator.class);
		handler = new UrlHandler(parentActivity, settingsStore, coordinator);

		handler.onPageStarted(webView, APP_URL + "/medic/login", null);
		handler.onPageFinished(webView, APP_URL + "/medic/login");

		verify(coordinator).onNavigationStarted(APP_URL + "/medic/login");
		verify(coordinator).onPageReady(webView, APP_URL + "/medic/login");
	}
	@Test
	public void mainFrameHttpErrorReleasesLoginOverlay() {
		FairvoiceLoginCoordinator coordinator = mock(FairvoiceLoginCoordinator.class);
		handler = new UrlHandler(parentActivity, settingsStore, coordinator);
		String url = "https://users-cote.fairvoice.net/sms-idp/login/start";
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse(url));
		when(webResourceRequest.isForMainFrame()).thenReturn(true);
		handler.onReceivedHttpError(webView, webResourceRequest, mock(WebResourceResponse.class));
		verify(coordinator).onHttpError(url, 0);
	}

	@Test
	public void mainFrameNetworkErrorReleasesLoginOverlay() {
		FairvoiceLoginCoordinator coordinator = mock(FairvoiceLoginCoordinator.class);
		handler = new UrlHandler(parentActivity, settingsStore, coordinator);
		String url = "https://users-cote.fairvoice.net/sms-idp/login/start";
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse(url));
		when(webResourceRequest.isForMainFrame()).thenReturn(true);
		WebResourceError error = mock(WebResourceError.class);
		when(error.getDescription()).thenReturn("Connection failed");
		handler.onReceivedError(webView, webResourceRequest, error);
		verify(coordinator, atLeastOnce()).onLoadFailed(url);
	}

	@Test
	public void subresourceFailuresDoNotInterruptLoginEvenAtRootUrl() {
		FairvoiceLoginCoordinator coordinator = mock(FairvoiceLoginCoordinator.class);
		handler = new UrlHandler(parentActivity, settingsStore, coordinator);
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse(APP_URL));
		when(webResourceRequest.isForMainFrame()).thenReturn(false);
		when(settingsStore.isRootUrl(APP_URL)).thenReturn(true);
		handler.onReceivedHttpError(webView, webResourceRequest, mock(WebResourceResponse.class));
		handler.onReceivedError(webView, webResourceRequest, mock(WebResourceError.class));
		verify(coordinator, never()).onLoadFailed(any());
		verify(coordinator, never()).onHttpError(any(), anyInt());
		verify(parentActivity, never()).evaluateJavascript(any(), anyBoolean());
	}

	@Test
	public void routedSsoForcesFreshAuthenticationBeforeLoadingProvider() throws Exception {
		RoutedSettingsStore settings = LoginRoutingTest.settings();
		FairvoiceLoginCoordinator coordinator = new FairvoiceLoginCoordinator(settings);
		coordinator.initialize(webView);
		coordinator.startAutomaticLogin(webView);
		coordinator.confirmNumber(webView, "+919876543210");
		handler = new UrlHandler(parentActivity, settings, coordinator);
		Uri authorize = Uri.parse("https://auth.fairvoice.net/auth/v1/oidc/authorize")
			.buildUpon().appendQueryParameter("redirect_uri", "https://hredd.fairvoice.net/medic/login/oidc")
			.appendQueryParameter("state", "unchanged+state").appendQueryParameter("prompt", "none").build();
		authorize = Uri.parse(authorize.toString() + "&scope=openid+email&scope=profile%20email");
		when(webResourceRequest.getUrl()).thenReturn(authorize);
		assertTrue(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		verify(parentActivity).setNativeBridgeEnabled(false);
		org.mockito.ArgumentCaptor<String> navigation = org.mockito.ArgumentCaptor.forClass(String.class);
		verify(webView, times(2)).loadUrl(navigation.capture());
		Uri fresh = Uri.parse(navigation.getValue());
		assertEquals("login", fresh.getQueryParameter("prompt"));
		assertEquals("0", fresh.getQueryParameter("max_age"));
		assertEquals("unchanged+state", fresh.getQueryParameter("state"));
		assertEquals(java.util.Arrays.asList("openid email", "profile email"), fresh.getQueryParameters("scope"));
		assertEquals("https://hredd.fairvoice.net/medic/login/oidc", fresh.getQueryParameter("redirect_uri"));
		when(webResourceRequest.getUrl()).thenReturn(fresh);
		assertFalse(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
	}

	@Test
	public void backendSwitchUpdatesAllowlistAndDoesNotTrustRelatedHosts() throws Exception {
		RoutedSettingsStore settings = LoginRoutingTest.settings();
		settings.select(settings.routing.backend("cote"), true);
		handler = new UrlHandler(parentActivity, settings, true);
		settings.select(settings.routing.backend("hredd"), true);
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("https://hredd.fairvoice.net/#/tasks"));
		assertFalse(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		for (String url : new String[] { "https://cote.fairvoice.net/#/tasks", "http://hredd.fairvoice.net/",
			"https://evil.hredd.fairvoice.net/", "https://user@hredd.fairvoice.net/" }) {
			when(webResourceRequest.getUrl()).thenReturn(Uri.parse(url));
			assertTrue(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
		}
		settings.select(settings.routing.manual, false);
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse("https://users-cote.fairvoice.net/sms-idp/authorize"));
		assertTrue(handler.shouldOverrideUrlLoading(webView, webResourceRequest));
	}

	@Test public void handledLoginFailureDoesNotLaunchGenericConnectionError() {
		FairvoiceLoginCoordinator coordinator = mock(FairvoiceLoginCoordinator.class);
		handler = new UrlHandler(parentActivity, settingsStore, coordinator);
		String url = APP_URL + "/medic/login";
		when(coordinator.onLoadFailed(url)).thenReturn(true);
		when(webResourceRequest.getUrl()).thenReturn(Uri.parse(url));
		when(webResourceRequest.isForMainFrame()).thenReturn(true);
		when(settingsStore.isRootUrl(url)).thenReturn(true);
		WebResourceError error = mock(WebResourceError.class);
		when(error.getErrorCode()).thenReturn(android.webkit.WebViewClient.ERROR_HOST_LOOKUP);
		when(error.getDescription()).thenReturn("offline");
		handler.onReceivedError(webView, webResourceRequest, error);
		handler.onReceivedError(webView, android.webkit.WebViewClient.ERROR_HOST_LOOKUP, "offline", url);
		verify(parentActivity, never()).startActivity(any());
		verify(parentActivity, never()).evaluateJavascript(any(), anyBoolean());
	}

}
