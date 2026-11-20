package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.BuildConfig.DEBUG;
import static org.medicmobile.webapp.mobile.MedicLog.error;
import static org.medicmobile.webapp.mobile.MedicLog.log;
import static org.medicmobile.webapp.mobile.MedicLog.trace;
import static org.medicmobile.webapp.mobile.MedicLog.warn;
import static org.medicmobile.webapp.mobile.SimpleJsonClient2.redactUrl;
import static org.medicmobile.webapp.mobile.Utils.createUseragentFrom;
import static org.medicmobile.webapp.mobile.Utils.isValidNavigationUrl;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.BidiFormatter;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.accessibility.AccessibilityManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;

import java.util.Arrays;
import java.util.Optional;

@SuppressWarnings({ "PMD.GodClass", "PMD.TooManyMethods" })
public class EmbeddedBrowserActivity extends Activity {

	private WebView container;
	private SettingsStore settings;
	private String appUrl;
	private MrdtSupport mrdt;
	private FilePickerHandler filePickerHandler;
	private SmsSender smsSender;
	private ChtExternalAppHandler chtExternalAppHandler;
	private MedicAndroidJavascript javascriptInterface;
	private FairvoiceLoginCoordinator fairvoiceLoginCoordinator;
	private FairvoiceLoginOverlay fairvoiceLoginOverlay;
	private FairvoicePhoneNumberFlow fairvoicePhoneNumberFlow;
	private FairvoiceSmsRetriever fairvoiceSmsRetriever;
	private FairvoicePushRegistration pushRegistration;
	private boolean resumed;
	private TextView incomingMessageBanner;
	private final Runnable hideIncomingMessage = () -> incomingMessageBanner.setVisibility(View.GONE);
	private boolean javascriptInterfaceEnabled;
	private boolean isMigrationRunning = false;

	private static final ValueCallback<String> IGNORE_RESULT = new ValueCallback<String>() {
		public void onReceiveValue(String result) { /* ignore */ }
	};
	private final ValueCallback<String> backButtonHandler = new ValueCallback<String>() {
		public void onReceiveValue(String result) {
			if(!"true".equals(result)) {
				EmbeddedBrowserActivity.this.moveTaskToBack(false);
			}
		}
	};


//> ACTIVITY LIFECYCLE METHODS
	@SuppressLint("ClickableViewAccessibility")
	@Override public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);

		requestWindowFeature(Window.FEATURE_NO_TITLE);
		if (!needsRoutingReadiness()) { initializeBrowser(SettingsStore.in(this)); return; }
		LoginRoutingReadiness gate = (LoginRoutingReadiness) getFragmentManager().findFragmentByTag("routing-readiness");
		if (gate == null) {
			gate = createRoutingReadiness();
			getFragmentManager().beginTransaction().add(gate, "routing-readiness").commit();
		}
	}

	boolean needsRoutingReadiness() { return !getString(R.string.login_routing_url).isEmpty(); }

	LoginRoutingReadiness createRoutingReadiness() { return new LoginRoutingReadiness(); }

	@SuppressLint("ClickableViewAccessibility")
	void initializeBrowser(SettingsStore readySettings) {
		initializeBrowser(readySettings, false);
	}

	@SuppressLint("ClickableViewAccessibility")
	void initializeBrowser(SettingsStore readySettings, boolean startupValidated) {
		if (container != null || isFinishing() || isDestroyed()) { return; }
		this.settings = readySettings;
		this.filePickerHandler = new FilePickerHandler(this);
		this.mrdt = new MrdtSupport(this);
		this.chtExternalAppHandler = new ChtExternalAppHandler(this);
		try {
			this.smsSender = SmsSender.createInstance(this);
		} catch (Exception ex) {
			error(ex, "Failed to create SmsSender.");
		}
		this.appUrl = settings.getAppUrl();
		if (settings instanceof RoutedSettingsStore) {
			fairvoiceLoginCoordinator = new FairvoiceLoginCoordinator((RoutedSettingsStore) settings);
			String endpoint = getString(R.string.login_routing_url);
			if (!endpoint.isEmpty()) {
				fairvoiceLoginCoordinator.setPreparation(callback -> LoginRoutingRepository.in(this).refresh(endpoint,
					result -> callback.accept(result.state == LoginRoutingRepository.State.VALID ? result.document.routing : null)),
					startupValidated);
			}
			fairvoiceSmsRetriever = new FairvoiceSmsRetriever(this, fairvoiceLoginCoordinator);
			fairvoiceLoginCoordinator.setSmsRetriever(fairvoiceSmsRetriever);
			fairvoiceLoginCoordinator.setBackendNavigationListener(() -> {
				settings = fairvoiceLoginCoordinator.settings();
				appUrl = settings.getAppUrl();
				if (container != null) {
					attachPushRegistration();
					enableUrlHandlers(container);
				}
				setNativeBridgeEnabled(container != null && LoginRouting.hasOrigin(container.getUrl(), appUrl));
			});
		}

		setContentView(R.layout.main);
		incomingMessageBanner = findViewById(R.id.incomingMessageBanner);
		View webviewContainer = findViewById(R.id.lytWebView);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
			ViewCompat.requestApplyInsets(webviewContainer.getRootView());
		}

		// Add an alarming red border if using configurable (i.e. dev)
		// app with a medic production server.
		if (settings.allowsConfiguration() && appUrl != null && appUrl.contains("app.medicmobile.org")) {
			webviewContainer.setPadding(10, 10, 10, 10);
			webviewContainer.setBackgroundResource(R.drawable.warning_background);
		}

		// Add a noticeable border to easily identify a training app
		if (BuildConfig.IS_TRAINING_APP) {
			webviewContainer.setPadding(10, 10, 10, 10);
			webviewContainer.setBackgroundResource(R.drawable.training_background);
		}

		container = findViewById(R.id.wbvMain);
		container.getSettings().setGeolocationEnabled(false);
		if (fairvoiceLoginCoordinator != null) {
			fairvoicePhoneNumberFlow = new FairvoicePhoneNumberFlow(this, fairvoiceLoginCoordinator);
			fairvoiceLoginCoordinator.setPhoneFormListener(fairvoicePhoneNumberFlow);
			fairvoiceLoginOverlay = new FairvoiceLoginOverlay(this, container, fairvoiceLoginCoordinator);
		}

		getFragmentManager()
			.beginTransaction()
			.add(new OpenSettingsDialogFragment(), OpenSettingsDialogFragment.class.getName())
			.commit();

		configureUserAgent();

		setUpUiClient(container);
		enableRemoteChromeDebugging();
		enableJavascript(container);
		enableStorage(container);

		pushRegistration = FairvoicePushRegistration.in(this);
		attachPushRegistration();
		boolean notificationTap = pushRegistration.handleNotificationTap(getIntent());
		enableUrlHandlers(container);

		if (settings.allowsConfiguration()) {
			toast(redactUrl(appUrl));
		}

		registerRetryConnectionBroadcastReceiver();

		initializeNotifications();

		if (fairvoiceLoginCoordinator != null && fairvoiceLoginCoordinator.initialize(container)) { return; }
		String recentNavigation = settings.getLastUrl();
		Intent appLinkIntent = getIntent();
		Uri appLinkData = notificationTap ? null : appLinkIntent.getData();
		if (appLinkData != null) {
			// The app has been opened via an app link.
			browseTo(appLinkData);
		} else if (isValidNavigationUrl(settings.getAppUrl(), recentNavigation)) {
			// The app has been opened normally, and the user can start where they left off.
			container.loadUrl(recentNavigation);
		} else {
			// The app has been opened normally, but no previous URL is available. (Maybe it is the first time.)
			browseTo(null);
		}
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		setIntent(intent);
		if (container != null && !pushRegistration.handleNotificationTap(intent)) { browseTo(intent.getData()); }
	}

	@SuppressWarnings("PMD.CallSuperFirst")
	@Override
	protected void onStart() {
		trace(this, "onStart() :: Checking Crosswalk migration ...");
		XWalkMigration xWalkMigration = new XWalkMigration(this.getApplicationContext());
		if (xWalkMigration.hasToMigrate()) {
			log(this, "onStart() :: Running Crosswalk migration ...");
			isMigrationRunning = true;
			Intent intent = new Intent(this, UpgradingActivity.class)
				.putExtra("isClosable", false)
				.putExtra("backPressedMessage", getString(R.string.waitMigration));
			startActivity(intent);
			xWalkMigration.run();
		} else {
			trace(this, "onStart() :: Crosswalk installation not found - skipping migration");
		}
		trace(this, "onStart() :: Checking Crosswalk migration done.");

		if (BuildConfig.IS_TRAINING_APP) {
			toast(getString(R.string.usingTrainingApp));
		}

		super.onStart();
	}

	@Override
	protected void onResume() {
		super.onResume();
		resumed = true;
		if (pushRegistration != null) { pushRegistration.resume(container, this::showIncomingMessage); }
	}

	@Override
	protected void onPause() {
		resumed = false;
		if (pushRegistration != null) { pushRegistration.pause(container); }
		super.onPause();
	}

	@Override
	public void onWindowFocusChanged(boolean hasFocus) {
		super.onWindowFocusChanged(hasFocus);
		if (hasFocus && pushRegistration != null) { pushRegistration.windowVisible(container); }
	}

	@Override
	protected void onStop() {
		if (container == null) { super.onStop(); return; }
		// Save session cookies and later refreshes before the process can be removed from recents.
		CookieManager.getInstance().flush();
		String recentNavigation = container.getUrl();
		if (isValidNavigationUrl(settings.getAppUrl(), recentNavigation)) {
			try {
				settings.setLastUrl(recentNavigation);
			} catch (SettingsException e) {
				error(e, "Error recording last URL loaded");
			}
		}
		super.onStop();
	}

	@Override
	protected void onDestroy() {
		if (pushRegistration != null) { pushRegistration.detach(container); }
		if (fairvoiceLoginOverlay != null) { fairvoiceLoginOverlay.destroy(); }
		if (fairvoiceLoginCoordinator != null) {
			fairvoiceLoginCoordinator.destroy();
		}
		if (container != null) {
			if (container.getParent() instanceof ViewGroup) {
				((ViewGroup) container.getParent()).removeView(container);
			}
			container.destroy();
			container = null;
		}
		super.onDestroy();
	}

	@Override public void onBackPressed() {
		if (container == null) { super.onBackPressed(); return; }
		trace(this, "onBackPressed()");
		if (fairvoiceLoginCoordinator != null && fairvoiceLoginCoordinator.isResetAvailable()) {
			fairvoiceLoginCoordinator.resetLogin(container);
			return;
		}
		if (fairvoiceLoginOverlay != null && fairvoiceLoginOverlay.isVisible()) {
			finish();
			return;
		}
		container.evaluateJavascript(
				"angular.element(document.body).injector().get('AndroidApi').v1.back()",
				backButtonHandler);
	}

	@Override
	protected void onActivityResult(int requestCd, int resultCode, Intent intent) {
		if (requestCd == FairvoicePhoneNumberFlow.REQUEST_CODE && fairvoicePhoneNumberFlow != null) {
			fairvoicePhoneNumberFlow.onHintResult(resultCode, intent);
			return;
		}
		Optional<RequestCode> requestCodeOpt = RequestCode.valueOf(requestCd);

		if (!requestCodeOpt.isPresent()) {
			trace(this, "onActivityResult() :: no handling for requestCode=%s", requestCd);
			return;
		}

		RequestCode requestCode = requestCodeOpt.get();

		try {
			trace(this, "onActivityResult() :: requestCode=%s, resultCode=%s", requestCode.name(), resultCode);

			switch (requestCode) {
				case FILE_PICKER_ACTIVITY:
					this.filePickerHandler.processResult(resultCode, intent);
					return;
				case GRAB_MRDT_PHOTO_ACTIVITY:
					processMrdtResult(requestCode, intent);
					return;
				case CHT_EXTERNAL_APP_ACTIVITY:
					processChtExternalAppResult(resultCode, intent);
					return;
				case ACCESS_STORAGE_PERMISSION:
					processStoragePermissionResult(resultCode, intent);
					return;
				case ACCESS_SEND_SMS_PERMISSION:
					this.smsSender.resumeProcess(resultCode);
					return;
				default:
					trace(this, "onActivityResult() :: no handling for requestCode=%s", requestCode.name());
			}
		} catch (Exception ex) {
			String action = intent == null ? null : intent.getAction();
			warn(ex, "Problem handling intent %s (%s) with requestCode=%s & resultCode=%s",
				intent, action, requestCode.name(), resultCode);
		}
	}


	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode == AppNotificationManager.REQUEST_NOTIFICATION_PERMISSION && grantResults.length > 0 &&
				grantResults[0] == PackageManager.PERMISSION_GRANTED) {
			initializeNotifications();
		}
	}

	private void initializeNotifications() {
		AppNotificationManager appNotificationManager = new AppNotificationManager(this);
		appNotificationManager.cancelTaskNotifications();
		if (!appNotificationManager.hasNotificationPermission()) {
			appNotificationManager.requestNotificationPermission(this);
			appNotificationManager.stopNotificationWorker();
			return;
		}
		appNotificationManager.startNotificationWorker();
	}

//> ACCESSORS
	MrdtSupport getMrdtSupport() {
		return this.mrdt;
	}

	SmsSender getSmsSender() {
		return this.smsSender;
	}

	ChtExternalAppHandler getChtExternalAppHandler() {
		return this.chtExternalAppHandler;
	}

//> PUBLIC API
	public void evaluateJavascript(final String js) {
		evaluateJavascript(js, true);
	}

	public void evaluateJavascript(final String js, final boolean useLoadUrl) {
		int maxUrlSize = 2097100; // Maximum character limit supported for loading as url.

		if (useLoadUrl && js.length() <= maxUrlSize) {
			// `WebView.loadUrl()` seems to be significantly faster than `WebView.evaluateJavascript()` on Tecno Y4.
			container.post(() -> container.loadUrl("javascript:" + js, null));
		} else {
			container.post(() -> container.evaluateJavascript(js, IGNORE_RESULT));
		}
	}

	public void errorToJsConsole(String message, Object... extras) {
		String formatted = String.format(message, extras);
		String escaped = formatted.replace("'", "\\'");
		evaluateJavascript("console.error('" + escaped + "');");
	}

	public boolean isMigrationRunning() {
		return isMigrationRunning;
	}

	public void setMigrationRunning(boolean migrationRunning) {
		isMigrationRunning = migrationRunning;
	}

//> PRIVATE HELPERS
	private void processChtExternalAppResult(int resultCode, Intent intentData) {
		String script = this.chtExternalAppHandler.processResult(resultCode, intentData);
		trace(this, "ChtExternalAppHandler :: Executing JavaScript: %s", script);
		evaluateJavascript(script);
	}

	private void processMrdtResult(RequestCode requestCode, Intent intent) {
		String js = mrdt.process(requestCode, intent);
		trace(this, "Executing JavaScript: %s", js);
		evaluateJavascript(js);
	}

	private void processStoragePermissionResult(int resultCode, Intent intent) {
		String triggerClass = intent == null ? null : intent.getStringExtra(RequestStoragePermissionActivity.TRIGGER_CLASS);

		if (FilePickerHandler.class.getName().equals(triggerClass)) {
			trace(this, "EmbeddedBrowserActivity :: Resuming FilePickerHandler process. Trigger:%s", triggerClass);
			this.filePickerHandler.resumeProcess(resultCode);
			return;
		}

		if (ChtExternalAppHandler.class.getName().equals(triggerClass)) {
			trace(this, "EmbeddedBrowserActivity :: Resuming ChtExternalAppHandler activity. Trigger:%s", triggerClass);
			this.chtExternalAppHandler.resumeActivity(resultCode);
			return;
		}

		trace(
			this,
			"EmbeddedBrowserActivity :: No handling for trigger: %s, requestCode: %s",
			triggerClass,
			RequestCode.ACCESS_STORAGE_PERMISSION.name()
		);
	}

	private void configureUserAgent() {
		String current = WebSettings.getDefaultUserAgent(this);
		container.getSettings().setUserAgentString(createUseragentFrom(current));
	}

	private void browseTo(Uri url) {
		if (fairvoiceLoginCoordinator != null && fairvoiceLoginCoordinator.isPreparationBlocked()) { return; }
		String urlToLoad = this.settings.getUrlToLoad(url);
		trace(this, "Pointing browser to: %s", redactUrl(urlToLoad));
		container.loadUrl(urlToLoad, null);
	}

	private void enableRemoteChromeDebugging() {
		WebView.setWebContentsDebuggingEnabled(DEBUG);
	}

	private void setUpUiClient(WebView container) {
		container.setWebChromeClient(new WebChromeClient() {
			@Override public boolean onConsoleMessage(ConsoleMessage cm) {
				if (!DEBUG) {
					return super.onConsoleMessage(cm);
				}
				trace(this, "onConsoleMessage() :: %s:%s | %s", cm.sourceId(), cm.lineNumber(), cm.message());
				return true;
			}

			@Override public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
				filePickerHandler.openPicker(fileChooserParams, filePathCallback);
				return true;
			}

			@Override public void onGeolocationPermissionsShowPrompt(final String origin, final GeolocationPermissions.Callback callback) {
				callback.invoke(origin, false, false);
			}
		});
	}

	@SuppressLint("SetJavaScriptEnabled")
	private void enableJavascript(WebView container) {
		container.getSettings().setJavaScriptEnabled(true);

		javascriptInterface = new MedicAndroidJavascript(this);
		javascriptInterface.setAlert(new Alert(this));

		javascriptInterface.setActivityManager((ActivityManager) this.getSystemService(Context.ACTIVITY_SERVICE));

		javascriptInterface.setConnectivityManager((ConnectivityManager) this.getSystemService(Context.CONNECTIVITY_SERVICE));

		setNativeBridgeEnabled(true);
	}

	void setNativeBridgeEnabled(boolean enabled) {
		if (javascriptInterfaceEnabled == enabled) {
			return;
		}
		if (enabled) {
			container.addJavascriptInterface(javascriptInterface, "medicmobile_android");
		} else {
			container.removeJavascriptInterface("medicmobile_android");
		}
		javascriptInterfaceEnabled = enabled;
	}

	private void enableStorage(WebView container) {
		WebSettings settings = container.getSettings();
		settings.setDomStorageEnabled(true);
		settings.setDatabaseEnabled(true);
	}

	private void enableUrlHandlers(WebView container) {
		container.setWebViewClient(new UrlHandler(this, settings, fairvoiceLoginCoordinator));
	}

	void onPushPageStarted(WebView view, String url) {
		if (pushRegistration != null) { pushRegistration.pageStarted(view, url); }
	}

	private void attachPushRegistration() {
		pushRegistration.attach(container, appUrl);
		if (resumed) { pushRegistration.resume(container, this::showIncomingMessage); }
	}

	void showIncomingMessage(String sender) {
		incomingMessageBanner.removeCallbacks(hideIncomingMessage);
		if (sender == null) {
			hideIncomingMessage.run();
			return;
		}
		String name = BidiFormatter.getInstance().unicodeWrap(sender.trim().replaceAll("\\s+", " "));
		incomingMessageBanner.setVisibility(View.VISIBLE);
		incomingMessageBanner.setText(getString(R.string.incoming_message_from, name));
		int duration = 5_000;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			duration = getSystemService(AccessibilityManager.class)
				.getRecommendedTimeoutMillis(duration, AccessibilityManager.FLAG_CONTENT_TEXT);
		}
		incomingMessageBanner.postDelayed(hideIncomingMessage, duration);
	}

	private void toast(String message) {
		if (message != null) {
			Toast.makeText(container.getContext(), message, Toast.LENGTH_LONG).show();
		}
	}

	private void registerRetryConnectionBroadcastReceiver() {
		BroadcastReceiver broadcastReceiver = new BroadcastReceiver() {
			@Override public void onReceive(Context context, Intent intent) {
				String action = intent.getAction();
				if (action.equals("retryConnection")) {
					// user fixed the connection and asked the app
					// to retry the load from the connection error activity
					evaluateJavascript("window.location.reload()", false);
				}
			}
		};
		ContextCompat.registerReceiver(
			getApplicationContext(),
			broadcastReceiver,
			new IntentFilter("retryConnection"),
			ContextCompat.RECEIVER_NOT_EXPORTED
		);
	}

//> ENUMS
	public enum RequestCode {
		ACCESS_STORAGE_PERMISSION(101),
		ACCESS_SEND_SMS_PERMISSION(102),
		CHT_EXTERNAL_APP_ACTIVITY(103),
		GRAB_MRDT_PHOTO_ACTIVITY(104),
		FILE_PICKER_ACTIVITY(105);

		private final int requestCode;

		RequestCode(int requestCode) {
			this.requestCode = requestCode;
		}

		public static Optional<RequestCode> valueOf(int code) {
			return Arrays
				.stream(RequestCode.values())
				.filter(e -> e.getCode() == code)
				.findFirst();
		}

		public int getCode() {
			return requestCode;
		}
	}

}
