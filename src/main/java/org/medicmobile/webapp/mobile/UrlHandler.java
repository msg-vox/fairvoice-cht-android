package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.ConnectionUtils.connectionErrorToString;
import static org.medicmobile.webapp.mobile.ConnectionUtils.isConnectionError;
import static org.medicmobile.webapp.mobile.MedicLog.log;
import static org.medicmobile.webapp.mobile.MedicLog.trace;
import static org.medicmobile.webapp.mobile.Utils.isUrlRelated;
import static org.medicmobile.webapp.mobile.Utils.restartApp;

import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.RequiresApi;
import androidx.browser.customtabs.CustomTabsIntent;

public class UrlHandler extends WebViewClient {
	private static final String SURVEY_BOTTOM_SPACING_SCRIPT =
		"(function() {" +
		"  if (document.getElementById('android-survey-bottom-spacing')) return;" +
		"  var style = document.createElement('style');" +
		"  style.id = 'android-survey-bottom-spacing';" +
		"  style.textContent = '.enketo { padding-bottom: 96px !important; }';" +
		"  document.head.appendChild(style);" +
		"})();";

	EmbeddedBrowserActivity parentActivity;
	SettingsStore settings;
	private final String oidcRedirectUriQueryParam;
	private final boolean keepFairvoiceOidcInWebView;
	private final FairvoiceLoginCoordinator fairvoiceLoginCoordinator;
	private boolean fairvoiceOidcInProgress;

	public UrlHandler(EmbeddedBrowserActivity parentActivity, SettingsStore settings) {
		this(parentActivity, settings, "fairvoice".equals(BuildConfig.FLAVOR), null);
	}

	UrlHandler(EmbeddedBrowserActivity parentActivity, SettingsStore settings, boolean keepFairvoiceOidcInWebView) {
		this(parentActivity, settings, keepFairvoiceOidcInWebView, null);
	}

	UrlHandler(EmbeddedBrowserActivity parentActivity, SettingsStore settings,
		FairvoiceLoginCoordinator fairvoiceLoginCoordinator) {
		this(parentActivity, settings, "fairvoice".equals(BuildConfig.FLAVOR), fairvoiceLoginCoordinator);
	}

	private UrlHandler(EmbeddedBrowserActivity parentActivity, SettingsStore settings,
		boolean keepFairvoiceOidcInWebView, FairvoiceLoginCoordinator fairvoiceLoginCoordinator) {
		this.parentActivity = parentActivity;
		this.settings = settings;
		this.oidcRedirectUriQueryParam = "redirect_uri=" + Uri.encode(this.settings.getAppUrl() + "/medic/login/oidc");
		this.keepFairvoiceOidcInWebView = keepFairvoiceOidcInWebView;
		this.fairvoiceLoginCoordinator = fairvoiceLoginCoordinator;
	}

	@Override
	public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
		Uri uri = request.getUrl();
		if (keepFairvoiceOidcInWebView && fairvoiceOidcInProgress && isAppOrigin(uri)) {
			fairvoiceOidcInProgress = false;
			parentActivity.setNativeBridgeEnabled(true);
			return false;
		}
		if (isUrlRelated(this.settings.getAppUrl(), uri)) {
			// Load all related URLs in the WebView
			return false;
		}
		if (keepFairvoiceOidcInWebView && isFairvoiceOidcUrl(uri)) {
			// Keep the OIDC redirects in this WebView and remove the native bridge
			// before loading identity-provider content.
			parentActivity.setNativeBridgeEnabled(false);
			fairvoiceOidcInProgress = true;
			return false;
		}
		if (isOidcProviderUrl(uri)) {
			launchCustomTab(uri);
			return true;
		}

		// Let Android decide what to do with unrelated URLs
		// unrelated URLs include `tel:` and `sms:` uri schemes
		Intent i = new Intent(Intent.ACTION_VIEW, uri);
		view.getContext().startActivity(i);
		return true;
	}

	private boolean isAppOrigin(Uri uri) {
		if (uri == null) {
			return false;
		}
		Uri appUri = Uri.parse(settings.getAppUrl());
		return appUri.getScheme().equals(uri.getScheme())
			&& appUri.getHost().equals(uri.getHost())
			&& appUri.getPort() == uri.getPort();
	}

	private boolean isFairvoiceOidcUrl(Uri uri) {
		if (uri == null || !"https".equals(uri.getScheme()) || uri.getPort() != -1) {
			return false;
		}
		boolean isRauthy = "auth.fairvoice.net".equals(uri.getHost());
		boolean isSmsIdp = "sms-idp.fairvoice.net".equals(uri.getHost());
		if (!isRauthy && !isSmsIdp) {
			return false;
		}
		if (fairvoiceOidcInProgress) {
			return true;
		}
		return isRauthy
			&& "/auth/v1/oidc/authorize".equals(uri.getPath())
			&& (settings.getAppUrl() + "/medic/login/oidc").equals(uri.getQueryParameter("redirect_uri"));
	}

	private void launchCustomTab(Uri uri) {
		CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder().build();
		customTabsIntent.launchUrl(this.parentActivity, uri);
	}

	/**
	 * Support OIDC login flow by allowing any URL that contains the current app_url as the redirect_uri.
	 */
	private boolean isOidcProviderUrl(Uri uriToTest) {
		if (uriToTest == null) {
			return false;
		}
		return uriToTest
			.toString()
			.contains(oidcRedirectUriQueryParam);
	}

	/**
	 * Support for SDK 21 and 22.
	 */
	@Override
	public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
		logError(errorCode, description, failingUrl);
		if (fairvoiceLoginCoordinator != null) { fairvoiceLoginCoordinator.onLoadFailed(failingUrl); }

		if (!this.settings.isRootUrl(failingUrl)) {
			super.onReceivedError(view, errorCode, description, failingUrl);
			return;
		}

		processError(view, errorCode, description);
	}

	@RequiresApi(23)
	@Override
	public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
		String failingUrl = request.getUrl().toString();
		String description = String.valueOf(error.getDescription());
		int code = error.getErrorCode();

		logError(code, description, failingUrl);
		if (!request.isForMainFrame()) {
			super.onReceivedError(view, request, error);
			return;
		}
		if (fairvoiceLoginCoordinator != null) {
			fairvoiceLoginCoordinator.onLoadFailed(failingUrl);
		}

		if (!this.settings.isRootUrl(failingUrl)) {
			super.onReceivedError(view, request, error);
			return;
		}

		processError(view, code, description);
	}

	@Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
		if (request.isForMainFrame() && fairvoiceLoginCoordinator != null) {
			fairvoiceLoginCoordinator.onLoadFailed(request.getUrl().toString());
		}
		super.onReceivedHttpError(view, request, response);
	}

	private void logError(int errorCode, String errorDescription, String failingUrl) {
		log(this, "onReceivedLoadError() :: url: %s, error code: %s, description: %s",
			originForLog(failingUrl), errorCode, errorDescription);
	}

	private String originForLog(String url) {
		if (url == null) {
			return "[no-url]";
		}
		Uri uri = Uri.parse(url);
		if (uri.getScheme() == null || uri.getHost() == null) {
			return "[non-http-url]";
		}
		return uri.getScheme() + "://" + uri.getHost();
	}

	private void processError(WebView view, int errorCode, String errorDescription) {
		if (isConnectionError(errorCode)) {
			startConnectionErrorActivity(view, errorCode, errorDescription);
			return;
		}

		this.parentActivity.evaluateJavascript(String.format(
			"const body = document.evaluate('/html/body', document).iterateNext();" +
				"if (body) {" +
				"  const content = document.createElement('div');" +
				"  content.innerHTML = '" +
				"<h1>Error loading page</h1>" +
				"<p>[%s] %s</p>" +
				"<button onclick=\"window.location.reload()\">Retry</button>" +
				"';" +
				"  body.appendChild(content);" +
				"}", errorCode, errorDescription), false);
	}

	private void startConnectionErrorActivity(WebView view, int errorCode, String errorDescription) {
		String connErrorInfo = connectionErrorToString(errorCode, errorDescription);
		Intent intent = new Intent(view.getContext(), ConnectionErrorActivity.class);
		intent.putExtra("connErrorInfo", connErrorInfo);

		if (this.parentActivity.isMigrationRunning()) {
			// Activity is not closable if the migration is running
			intent
				.putExtra("isClosable", false)
				.putExtra("backPressedMessage", this.parentActivity.getString(R.string.waitMigration));
		}

		this.parentActivity.startActivity(intent);
	}

	/**
	 *  Check how the migration process is going if it was started.
	 *  Because most of the cases after the XWalk -> WebView migration process ends
	 * 	the cookies are not available for unknowns reasons, making the webapp to
	 * 	redirect the user to the login page instead of the main page.
	 * 	If these conditions are met: migration running + /login page + no cookies,
	 * 	the app is restarted to refresh the WebView and prevent the user to
	 * 	login again.
	 */
	@Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
		if (fairvoiceLoginCoordinator != null) {
			fairvoiceLoginCoordinator.onNavigationStarted(url);
		}
		boolean isMigrationRunning = this.parentActivity.isMigrationRunning();
		trace(this, "onPageStarted() :: origin: %s, isMigrationRunning: %s",
			originForLog(url), isMigrationRunning);

		if (isMigrationRunning && url.contains("/login")) {
			this.parentActivity.setMigrationRunning(false);
			CookieManager cookieManager = CookieManager.getInstance();
			String cookie = cookieManager.getCookie(this.settings.getAppUrl());
			if (cookie == null) {
				log(this, "onPageStarted() :: Migration process in progress, and " +
					"cookies were not loaded, restarting ...");
				restartApp(view.getContext());
			}
			trace(this, "onPageStarted() :: Cookies loaded, skipping restart");
		}
	}

	@Override public void onPageFinished(WebView view, String url) {
		if (url != null && isAppOrigin(Uri.parse(url))) {
			// The web app keeps the bottom navigation visible while Enketo forms scroll.
			// Leave room after each form so its last question and buttons can clear it.
			view.evaluateJavascript(SURVEY_BOTTOM_SPACING_SCRIPT, null);
		}
		if (fairvoiceLoginCoordinator != null) {
			fairvoiceLoginCoordinator.onPageReady(view, url);
		}
		trace(this, "onPageFinished() :: origin: %s", originForLog(url));
		// Broadcast the event so if the connection error
		// activity is listening it will close
		Intent intent = new Intent("onPageFinished");
		intent.setPackage(this.parentActivity.getPackageName());
		this.parentActivity.sendBroadcast(intent);
	}
}
