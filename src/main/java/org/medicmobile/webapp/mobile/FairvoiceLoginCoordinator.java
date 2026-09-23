package org.medicmobile.webapp.mobile;

import android.net.Uri;
import android.webkit.WebView;

import org.json.JSONTokener;

import java.util.HashSet;
import java.util.Set;

/** Tracks the visible Fairvoice login flow. Page interaction is added in later steps. */
final class FairvoiceLoginCoordinator {
	enum State { IDLE, CHT_LOGIN, RAUTHY_SELECTION, PHONE_ENTRY, AWAITING_SMS,
		CODE_ENTRY, COMPLETE, MANUAL_FALLBACK }

	private enum Page { CHT_LOGIN, CHT_RETURN, RAUTHY, SMS, OTHER }

	private static final int MAX_PROBES = 20;
	private static final long PROBE_INTERVAL_MS = 250;
	private static final String LOGIN_PROBE = "(function(){return " +
		"document.querySelector('form#form[action=\"/medic/login\"] button#login-sso')" +
		"&&document.querySelector('input#user[name=\"user\"]')?'login':''})()";
	private static final String RETURN_PROBE = "(function(){return " +
		"document.querySelector('app-root > div.app-root.bootstrapped')" +
		"&&!document.querySelector('#login-sso')?'complete':''})()";
	private static final String RAUTHY_PROBE = "(function(){return " +
		"document.querySelector('button[name=\"Login: FairVoice SMS\"][type=\"button\"]')" +
		"?'rauthy':''})()";
	private static final String SMS_PROBE = "(function(){if(document.querySelector('p.error')" +
		"&&document.querySelector('input[name=\"otp\"]'))return 'error';" +
		"if(document.querySelector('form[action=\"/sms-idp/login/verify\"] input[name=\"otp\"]'))" +
		"return 'code';" +
		"return document.querySelector('form[action=\"/sms-idp/login/start\"] input[name=\"identity\"]')" +
		"?'phone':''})()";

	private State state = State.IDLE;
	private long navigationId;
	private long attemptId;
	private long lastLoginNavigationId = -1;
	private String currentUrl;
	private boolean destroyed;
	private final Set<String> actions = new HashSet<>();

	State getState() { return state; }
	long getNavigationId() { return navigationId; }
	long getAttemptId() { return attemptId; }

	void onNavigationStarted(String url) {
		if (destroyed) { return; }
		navigationId++;
		currentUrl = url;
		actions.clear();
	}

	void onPageReady(WebView view, String url) {
		if (destroyed || currentUrl == null || !currentUrl.equals(url)) { return; }
		Page page = pageFor(url);
		if (page == Page.OTHER || (state == State.IDLE && page != Page.CHT_LOGIN)) {
			if (state != State.IDLE && state != State.COMPLETE && state != State.MANUAL_FALLBACK) {
				state = State.MANUAL_FALLBACK;
			}
			return;
		}
		if (page == Page.CHT_RETURN && state == State.IDLE) { return; }
		if (state == State.MANUAL_FALLBACK && page != Page.CHT_LOGIN && page != Page.CHT_RETURN) {
			return;
		}
		probe(view, url, page, navigationId, attemptId, 0);
	}

	private void probe(WebView view, String url, Page page, long navigation, long attempt, int count) {
		if (!isCurrent(view, url, navigation, attempt)) { return; }
		String script = page == Page.CHT_LOGIN ? LOGIN_PROBE : page == Page.CHT_RETURN
			? RETURN_PROBE : page == Page.RAUTHY ? RAUTHY_PROBE : SMS_PROBE;
		view.evaluateJavascript(script, result -> {
			if (!isCurrent(view, url, navigation, attempt)) { return; }
			String match = decode(result);
			if (accept(page, match)) { return; }
			if (count + 1 < MAX_PROBES) {
				view.postDelayed(() -> probe(view, url, page, navigation, attempt, count + 1), PROBE_INTERVAL_MS);
			} else if (state != State.IDLE && state != State.COMPLETE) {
				state = State.MANUAL_FALLBACK;
			}
		});
	}

	private boolean isCurrent(WebView view, String url, long navigation, long attempt) {
		return !destroyed && navigationId == navigation && attemptId == attempt
			&& url.equals(currentUrl) && url.equals(view.getUrl());
	}

	private static String decode(String result) {
		try {
			Object value = new JSONTokener(result).nextValue();
			return value instanceof String ? (String) value : "";
		} catch (Exception ignored) {
			return "";
		}
	}

	private boolean accept(Page page, String match) {
		if (page == Page.CHT_LOGIN && "login".equals(match)) {
			if (lastLoginNavigationId == navigationId) { return true; }
			lastLoginNavigationId = navigationId;
			attemptId++;
			actions.clear();
			state = State.CHT_LOGIN;
			return true;
		}
		if (state == State.IDLE || state == State.COMPLETE) {
			return false;
		}
		if (state == State.CHT_LOGIN && page == Page.RAUTHY && "rauthy".equals(match)) {
			state = State.RAUTHY_SELECTION;
			return true;
		}
		if (state == State.RAUTHY_SELECTION && page == Page.SMS && "phone".equals(match)) {
			state = State.PHONE_ENTRY;
			return true;
		}
		if (state == State.PHONE_ENTRY && page == Page.SMS && "code".equals(match)) {
			state = State.AWAITING_SMS;
			return true;
		}
		if (page == Page.SMS && "error".equals(match)) {
			state = State.MANUAL_FALLBACK;
			return true;
		}
		if ((state == State.AWAITING_SMS || state == State.CODE_ENTRY || state == State.MANUAL_FALLBACK)
			&& page == Page.CHT_RETURN && "complete".equals(match)) {
			state = State.COMPLETE;
			actions.clear();
			return true;
		}
		return false;
	}

	/** Reserve an action once for the current page and attempt. Future steps use this for submissions. */
	boolean runOnce(State expected, long navigation, long attempt, String action, Runnable work) {
		if (destroyed || state != expected || navigationId != navigation || attemptId != attempt
			|| !actions.add(action)) { return false; }
		work.run();
		return true;
	}

	void onCodeAvailable(long navigation, long attempt) {
		if (!destroyed && state == State.AWAITING_SMS && navigationId == navigation && attemptId == attempt) {
			state = State.CODE_ENTRY;
		}
	}

	void cancel() {
		navigationId++;
		currentUrl = null;
		actions.clear();
		state = State.MANUAL_FALLBACK;
	}

	void destroy() {
		cancel();
		destroyed = true;
	}

	private static Page pageFor(String url) {
		if (url == null) { return Page.OTHER; }
		Uri uri = Uri.parse(url);
		if (!"https".equals(uri.getScheme()) || uri.getPort() != -1) { return Page.OTHER; }
		String path = uri.getPath();
		if ("cht-staging.fairvoice.net".equals(uri.getHost())) {
			if ("/medic/login".equals(path)) { return Page.CHT_LOGIN; }
			if ("/".equals(path)) { return Page.CHT_RETURN; }
		} else if ("auth.fairvoice.net".equals(uri.getHost())
			&& "/auth/v1/oidc/authorize".equals(path)) {
			return Page.RAUTHY;
		} else if ("sms-idp.fairvoice.net".equals(uri.getHost())
			&& ("/sms-idp/authorize".equals(path) || "/sms-idp/login/start".equals(path)
				|| "/sms-idp/login/verify".equals(path))) {
			return Page.SMS;
		}
		return Page.OTHER;
	}
}
