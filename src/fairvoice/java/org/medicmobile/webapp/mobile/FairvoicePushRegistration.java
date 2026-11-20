package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.warn;

import android.annotation.SuppressLint;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.webkit.WebView;

import androidx.annotation.AnyThread;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/** Owns the journal for one installation and serializes requests through the active CHT document. */
final class FairvoicePushRegistration {
	private static final String BRIDGE = "fairvoice_push_registration";
	private static final String ACCOUNT_PREFIX = "org.couchdb.user:";
	private static final String INSTALLATION_KEY = "installation_key";
	private static final String DEPLOYMENT = "deployment";
	private static final String ACCOUNT = "account_id";
	private static final String GENERATION = "generation";
	private static final String BINDING = "recipient_binding";
	private static final String PENDING_TOKEN = "pending_token";
	private static final String ACKNOWLEDGED_TOKEN = "acknowledged_token";
	private static final String FCM_TOKEN = "fcm_token";
	private static final String REGISTER = "register";
	private static final String REFRESH = "refresh";
	private static final String UNREGISTER = "unregister";
	private static final String SIGNED_OUT = "signed_out";
	private static final long MAX_GENERATION = 9007199254740991L;
	private static final long REQUEST_TIMEOUT_MS = 10_000;
	private static final long MAX_RETRY_MS = 60_000;
	private static final long DELIVERY_RETRY_MS = 5_000;
	private static final char[] HEX = "0123456789abcdef".toCharArray();
	private static final SecureRandom RANDOM = new SecureRandom();

	private static FairvoicePushRegistration instance;

	static synchronized FairvoicePushRegistration in(Context context) {
		if (instance == null) {
			instance = new FairvoicePushRegistration(context.getApplicationContext(), "fairvoice-push-registration");
		}
		return instance;
	}

	private record Request(String id, String operation, String token) {}

	private final Context context;
	private final SharedPreferences store;
	private final FairvoiceMessageJournal messages;
	private final FairvoiceNotificationTaps taps;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable retry = this::retryRegistration;
	private final Runnable timeout = this::requestTimedOut;
	private final Runnable retryDeliveries = this::retryDeliveries;
	private final Set<String> dispatchedDeliveries = new HashSet<>();
	private volatile boolean storageFailed;
	private WebView view;
	private boolean listenerInstalled;
	private boolean trustedPage;
	private boolean signInPage;
	private String deployment;
	private String account;
	private String latestToken;
	private long tokenRevision;
	private boolean tokenReadPending;
	private Consumer<JSONObject> reply;
	private Consumer<String> banner;
	private boolean deliveryReady;
	private boolean deliveryRetryScheduled;
	private Request request;
	private long retryMs = 1_000;

	FairvoicePushRegistration(Context context, String preferencesName) {
		this.context = context;
		// The application excludes shared preferences from cloud backup and device transfer.
		store = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE);
		messages = new FairvoiceMessageJournal(context, preferencesName + "-foreground");
		taps = new FairvoiceNotificationTaps(context, preferencesName + "-taps");
	}

	void attach(WebView browser, String url) {
		String origin = originOf(url);
		if (browser == view && origin.equals(deployment)) { return; }
		detach(view);
		view = browser;
		selectDeployment(origin);
		if (browser == null || origin.isEmpty()) { return; }
		if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
			installListener(browser, origin);
		}
	}

	@android.annotation.SuppressLint("RequiresFeature")
	private void installListener(WebView browser, String origin) {
		WebViewCompat.addWebMessageListener(browser, BRIDGE, Collections.singleton(origin),
			(sourceView, message, sourceOrigin, mainFrame, proxy) -> {
				if (sourceView != view || !mainFrame || !trustedPage || !origin.equals(deployment)
					|| !origin.equals(originOf(sourceOrigin.toString())) || !origin.equals(originOf(sourceView.getUrl()))) {
					return;
				}
				try {
					handleMessage(new JSONObject(message.getData()), response -> proxy.postMessage(response.toString()));
				} catch (JSONException ignored) {
					warn(this, "Ignoring an invalid push registration bridge message");
				}
			});
		listenerInstalled = true;
	}

	void detach(WebView browser) {
		if (browser != view) { return; }
		pause(browser);
		if (listenerInstalled) {
			if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
				WebViewCompat.removeWebMessageListener(browser, BRIDGE);
			}
		}
		listenerInstalled = false;
		view = null;
		trustedPage = false;
		signInPage = false;
		closeDocument();
	}

	void pageStarted(WebView browser, String url) {
		if (browser != view) { return; }
		closeDocument();
		String path = url == null ? null : Uri.parse(url).getPath();
		boolean login = path != null && path.matches("(?:/[^/]+)?/login(?:/.*)?");
		boolean sameDeployment = !deployment.isEmpty() && deployment.equals(originOf(url));
		signInPage = (sameDeployment && login) || (!sameDeployment && isSelectedAuthenticationOrigin(url));
		trustedPage = sameDeployment && !signInPage;
		if (sameDeployment ? login : !signInPage) { clearAssociation(); }
	}

	private boolean isSelectedAuthenticationOrigin(String url) {
		if (!(SettingsStore.in(context) instanceof RoutedSettingsStore settings)
			|| !originOf(settings.getAppUrl()).equals(deployment)) { return false; }
		String authOrigin = settings.selected().authOrigin;
		return authOrigin != null && authOrigin.equals(originOf(url));
	}

	void resume(WebView browser, Consumer<String> presenter) {
		if (browser != view || browser == null) { return; }
		banner = presenter;
		if (reply != null) { retryRegistration(); }
		flushDeliveries();
	}

	void pause(WebView browser) {
		if (browser != view) { return; }
		if (banner != null) { banner.accept(null); }
		banner = null;
		cancelDeliveryRetry();
		dispatchedDeliveries.clear();
	}

	void windowVisible(WebView browser) {
		if (browser == view) { flushDeliveries(); }
	}

	@AnyThread
	@SuppressLint("ThreadConstraint") // The direct call is guarded by the main looper check.
	void receiveMessage(Map<String, String> data, long sentAt, int ttl) {
		if (Looper.myLooper() == main.getLooper()) {
			deliverMessage(data, sentAt, ttl);
			return;
		}
		// Serialize with WebView session changes and keep the FCM callback alive until delivery finishes.
		FutureTask<Void> delivery = new FutureTask<>(() -> deliverMessage(data, sentAt, ttl), null);
		if (!main.post(delivery)) { return; }
		try {
			delivery.get();
		} catch (InterruptedException interrupted) {
			delivery.cancel(false);
			Thread.currentThread().interrupt();
		} catch (ExecutionException failed) {
			throw new IllegalStateException("Unable to deliver Fairvoice push message", failed.getCause());
		}
	}

	private void deliverMessage(Map<String, String> data, long sentAt, int ttl) {
		String binding = data.get(BINDING);
		if (signInPage || !matchesBinding(binding)) { return; }
		boolean foreground = isForeground();
		if (!foreground) {
			String configuredOrigin = originOf(SettingsStore.in(context).getAppUrl());
			if (configuredOrigin.isEmpty() || !configuredOrigin.equals(store.getString(DEPLOYMENT, ""))) { return; }
		}
		JSONObject detail = messages.record(data, binding, sentAt, ttl, System.currentTimeMillis(), foreground);
		if (detail == null) { return; }
		if (foreground) {
			banner.accept(detail.optString("sender_display_name"));
			flushDeliveries();
		} else {
			FairvoiceMessagingService.showNotification(context, detail, taps);
		}
	}

	boolean handleNotificationTap(Intent intent) {
		if (!FairvoiceMessagingService.OPEN_CONVERSATION.equals(intent.getAction())) { return false; }
		String binding = store.getString(BINDING, "");
		if (!matchesBinding(binding) || !store.getString(DEPLOYMENT, "").equals(deployment)) { return true; }
		String payload = intent.getStringExtra(FairvoiceMessagingService.TAP_DETAIL);
		if (payload == null) { return true; }
		try {
			String id = new JSONObject(payload).optString("delivery_id");
			// The exported activity accepts only IDs already issued by this installation.
			if (taps.activate(id, binding, System.currentTimeMillis())) { flushDeliveries(); }
		} catch (JSONException ignored) {
			warn(this, "Ignoring an invalid notification tap");
		}
		return true;
	}

	private boolean isForeground() {
		return banner != null && trustedPage && listenerInstalled && view != null
			&& view.isShown() && view.getWindowVisibility() == View.VISIBLE;
	}

	void selectDeployment(String origin) {
		if (!origin.equals(deployment)) { closeDocument(); }
		deployment = origin;
		String stored = store.getString(DEPLOYMENT, "");
		if (!stored.isEmpty() && !origin.equals(stored)) { clearAssociation(); }
	}

	void receiveToken(String token) {
		main.post(() -> {
			if (!validToken(token)) { return; }
			tokenRevision++;
			latestToken = token;
			kick();
		});
	}

	boolean matchesBinding(String binding) {
		return !storageFailed && binding != null && validBinding(binding) && binding.equals(store.getString(BINDING, ""));
	}

	void handleMessage(JSONObject message, Consumer<JSONObject> sender) {
		switch (message.optString("type")) {
			case "session":
				openSession(message.optString(ACCOUNT), sender);
				break;
			case "online":
				if (reply != null) { retryRegistration(); }
				break;
			case "logout":
				logout(sender);
				break;
			case "result":
				handleResult(message);
				break;
			case "ready":
				readyForDeliveries(message);
				break;
			case "acknowledge":
				acknowledgeDelivery(message);
				break;
			default:
				break;
		}
	}

	private void readyForDeliveries(JSONObject message) {
		if (!"1".equals(message.optString("version")) || !isCurrentDeliverySession(message)) { return; }
		deliveryReady = true;
		flushDeliveries();
	}

	private boolean isCurrentDeliverySession(JSONObject message) {
		return account != null && account.equals(message.optString(ACCOUNT)) && matchesBinding(message.optString(BINDING));
	}

	private void acknowledgeDelivery(JSONObject message) {
		if (!deliveryReady || !isCurrentDeliverySession(message)) { return; }
		String deliveryId = message.optString("delivery_id");
		String binding = message.optString(BINDING);
		String status = message.optString("status");
		long now = System.currentTimeMillis();
		boolean terminal = "handled".equals(status) || "discarded".equals(status);
		if (terminal && (messages.acknowledge(binding, deliveryId, status, now) || taps.acknowledge(deliveryId, binding, now))) {
			dispatchedDeliveries.remove(deliveryId);
		}
		flushDeliveries();
	}

	private void flushDeliveries() {
		String binding = store.getString(BINDING, "");
		if (!isForeground() || !deliveryReady || reply == null || !matchesBinding(binding)) { return; }
		long now = System.currentTimeMillis();
		List<JSONObject> receipts = messages.pending(binding, now);
		List<JSONObject> pendingTaps = taps.pending(binding, now);
		dispatchDeliveries("received", receipts);
		dispatchDeliveries("tapped", pendingTaps);
		if (receipts.isEmpty() && pendingTaps.isEmpty()) {
			cancelDeliveryRetry();
			dispatchedDeliveries.clear();
		} else if (!deliveryRetryScheduled) {
			deliveryRetryScheduled = true;
			main.postDelayed(retryDeliveries, DELIVERY_RETRY_MS);
		}
	}

	private void dispatchDeliveries(String type, List<JSONObject> deliveries) {
		for (JSONObject detail : deliveries) {
			if (dispatchedDeliveries.add(detail.optString("delivery_id"))) {
				reply.accept(json("type", type, "detail", detail));
			}
		}
	}

	private void retryDeliveries() {
		deliveryRetryScheduled = false;
		dispatchedDeliveries.clear();
		flushDeliveries();
	}

	private void resetDeliveryReadiness() {
		deliveryReady = false;
		dispatchedDeliveries.clear();
		cancelDeliveryRetry();
	}

	private void cancelDeliveryRetry() {
		main.removeCallbacks(retryDeliveries);
		deliveryRetryScheduled = false;
	}

	private void openSession(String accountId, Consumer<JSONObject> sender) {
		if (deployment == null || deployment.isEmpty() || !accountId.startsWith(ACCOUNT_PREFIX)
			|| accountId.length() <= ACCOUNT_PREFIX.length() || accountId.length() > 1024) {
			return;
		}
		if (request != null && UNREGISTER.equals(request.operation())) { return; }
		String previousAccount = store.getString(ACCOUNT, "");
		if (!previousAccount.isEmpty() && !accountId.equals(previousAccount)) {
			closeDocument();
			clearAssociation();
		}
		account = accountId;
		reply = sender;
		publishRegistration();
		retryRegistration();
	}

	private void retryRegistration() {
		if (account == null || storageFailed) { return; }
		main.removeCallbacks(retry);
		readFirebaseToken();
		kick();
	}

	private void readFirebaseToken() {
		if (tokenReadPending || FirebaseApp.getApps(context).isEmpty()) { return; }
		tokenReadPending = true;
		long revision = tokenRevision;
		FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
			tokenReadPending = false;
			if (revision == tokenRevision && task.isSuccessful() && validToken(task.getResult())) {
				latestToken = task.getResult();
				kick();
			} else if (!task.isSuccessful() && latestToken == null && account != null && request == null) {
				scheduleRetry();
			}
		});
	}

	private void kick() {
		if (account == null || request != null || storageFailed || latestToken == null) { return; }
		main.removeCallbacks(retry);
		String key = store.getString(INSTALLATION_KEY, "");
		if (key.isEmpty()) {
			key = newInstallationKey();
			if (!save(store.edit().putString(INSTALLATION_KEY, key))) { return; }
		}

		String binding = store.getString(BINDING, "");
		String acknowledged = store.getString(ACKNOWLEDGED_TOKEN, "");
		if (!account.equals(store.getString(ACCOUNT, "")) || (!binding.isEmpty() && acknowledged.isEmpty())) {
			if (!beginGeneration()) { return; }
			binding = "";
			acknowledged = "";
		}

		String token = store.getString(PENDING_TOKEN, "");
		if (token.isEmpty()) {
			if (!binding.isEmpty() && latestToken.equals(acknowledged)) { return; }
			token = latestToken;
			if (!save(store.edit().putString(PENDING_TOKEN, token))) { return; }
		}

		JSONObject body = binding.isEmpty()
			? json(INSTALLATION_KEY, key, GENERATION, store.getLong(GENERATION, 0), FCM_TOKEN, token)
			: json(INSTALLATION_KEY, key, BINDING, binding, "previous_fcm_token", acknowledged, FCM_TOKEN, token);
		dispatch(binding.isEmpty() ? REGISTER : REFRESH, account, token, body, reply);
	}

	private boolean beginGeneration() {
		long generation = store.getLong(GENERATION, 0);
		if (generation >= MAX_GENERATION) {
			warn(this, "Push registration generation is exhausted");
			clearAssociation();
			return false;
		}
		boolean saved = save(withoutAssociation(store.edit()).putLong(GENERATION, generation + 1)
			.putString(DEPLOYMENT, deployment).putString(ACCOUNT, account));
		clearMessageAlerts();
		publishRegistration();
		return saved;
	}

	private void dispatch(String operation, String accountId, String token, JSONObject body, Consumer<JSONObject> sender) {
		request = new Request(UUID.randomUUID().toString(), operation, token);
		main.postDelayed(timeout, REQUEST_TIMEOUT_MS);
		sender.accept(json("type", "request", "id", request.id(), "operation", operation, ACCOUNT, accountId, "body", body));
	}

	private void handleResult(JSONObject message) {
		if (request == null || !request.id().equals(message.optString("id"))) { return; }
		Request completed = request;
		clearRequest();
		if (UNREGISTER.equals(completed.operation())) {
			finishLogout();
			return;
		}
		int status = message.optInt("status");
		String binding = message.optString(BINDING);
		if (status == 200 && validBinding(binding)) {
			if (REFRESH.equals(completed.operation()) && !matchesBinding(binding)) {
				if (beginGeneration()) { scheduleRetry(); }
				return;
			}
			if (!save(store.edit().putString(BINDING, binding).putString(ACKNOWLEDGED_TOKEN, completed.token())
				.remove(PENDING_TOKEN))) { return; }
			retryMs = 1_000;
			publishRegistration();
			kick();
		} else if (status == 401 || status == 412) {
			clearAssociation();
			publishRegistration();
			closeDocument();
		} else if (status == 409 || (status == 403 && REFRESH.equals(completed.operation()))) {
			if (beginGeneration()) { scheduleRetry(); }
		} else {
			scheduleRetry();
		}
	}

	private void logout(Consumer<JSONObject> sender) {
		if (request != null && UNREGISTER.equals(request.operation())) { return; }
		String key = store.getString(INSTALLATION_KEY, "");
		String binding = store.getString(BINDING, "");
		String previousAccount = store.getString(ACCOUNT, "");
		closeDocument();
		clearAssociation();
		reply = sender;
		publishRegistration();
		if (key.isEmpty() || binding.isEmpty() || previousAccount.isEmpty()) {
			finishLogout();
			return;
		}
		dispatch(UNREGISTER, previousAccount, null, json(INSTALLATION_KEY, key, BINDING, binding), sender);
	}

	private void finishLogout() {
		Consumer<JSONObject> sender = reply;
		closeDocument();
		if (sender != null) { sender.accept(json("type", SIGNED_OUT)); }
	}

	private void requestTimedOut() {
		if (request == null) { return; }
		boolean signingOut = UNREGISTER.equals(request.operation());
		clearRequest();
		if (signingOut) {
			finishLogout();
		} else {
			scheduleRetry();
		}
	}

	private void scheduleRetry() {
		main.removeCallbacks(retry);
		main.postDelayed(retry, retryMs);
		retryMs = Math.min(retryMs * 2, MAX_RETRY_MS);
	}

	private void closeDocument() {
		resetDeliveryReadiness();
		clearRequest();
		main.removeCallbacks(retry);
		reply = null;
		account = null;
		retryMs = 1_000;
	}

	private void clearRequest() {
		main.removeCallbacks(timeout);
		request = null;
	}

	private void publishRegistration() {
		if (reply == null) { return; }
		String binding = store.getString(BINDING, "");
		reply.accept(matchesBinding(binding) && account != null
			? json("type", "registration", ACCOUNT, account, BINDING, binding)
			: json("type", "registration"));
	}

	private void clearAssociation() {
		if (store.contains(ACCOUNT)) { save(withoutAssociation(store.edit())); }
		clearMessageAlerts();
	}

	private void clearMessageAlerts() {
		resetDeliveryReadiness();
		messages.clear();
		taps.clear();
		if (banner != null) { banner.accept(null); }
		NotificationManager notifications = context.getSystemService(NotificationManager.class);
		for (StatusBarNotification active : notifications.getActiveNotifications()) {
			String tag = active.getTag();
			if (tag != null && tag.startsWith(FairvoiceMessagingService.NOTIFICATION_TAG_PREFIX)) {
				notifications.cancel(tag, active.getId());
			}
		}
	}

	private static SharedPreferences.Editor withoutAssociation(SharedPreferences.Editor editor) {
		return editor.remove(DEPLOYMENT).remove(ACCOUNT).remove(BINDING).remove(ACKNOWLEDGED_TOKEN).remove(PENDING_TOKEN);
	}

	private boolean save(SharedPreferences.Editor editor) {
		if (editor.commit()) { return true; }
		storageFailed = true;
		warn(this, "Unable to persist push registration state");
		return false;
	}

	private static String originOf(String url) {
		if (url == null) { return ""; }
		Uri uri = Uri.parse(url);
		String host = uri.getHost();
		if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null) { return ""; }
		int port = uri.getPort();
		return "https://" + host.toLowerCase(Locale.ROOT) + (port == -1 || port == 443 ? "" : ":" + port);
	}

	private static boolean validToken(String token) {
		return token != null && token.matches("[!-~]{1,4096}");
	}

	private static boolean validBinding(String binding) {
		return binding.matches("[!-~]{1,128}");
	}

	private static String newInstallationKey() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		char[] key = new char[bytes.length * 2];
		for (int index = 0; index < bytes.length; index++) {
			int value = bytes[index] & 0xff;
			key[index * 2] = HEX[value >>> 4];
			key[index * 2 + 1] = HEX[value & 0x0f];
		}
		return new String(key);
	}

	private static JSONObject json(Object... pairs) {
		JSONObject result = new JSONObject();
		try {
			for (int index = 0; index < pairs.length; index += 2) {
				result.put((String) pairs[index], pairs[index + 1]);
			}
			return result;
		} catch (JSONException exception) {
			throw new IllegalStateException(exception);
		}
	}
}
