package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.log;

import android.net.Uri;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.HashSet;
import java.util.Set;

/** Tracks and drives the visible Fairvoice login flow. */
final class FairvoiceLoginCoordinator {
	interface PhoneFormListener {
		void onPhoneFormReady(WebView view, long navigation, long attempt);
		void onPhoneFormLeft();
	}
	enum State { IDLE, CHT_LOGIN, RAUTHY_SELECTION, PHONE_ENTRY, AWAITING_SMS,
		CODE_ENTRY, COMPLETE, MANUAL_FALLBACK }

	/** UI intent is separate from authentication state: forms can be submitting. */
	enum Presentation { CHOICE, HIDDEN, PREPARING, REQUESTING_CODE, PHONE_READY, CODE_READY, SIGNING_IN, COMPLETE, FALLBACK }
	interface PresentationListener {
		void onPresentationChanged(Presentation presentation, long navigation, long attempt);
	}

	private enum Page { CHT_LOGIN, CHT_RETURN, CHT_CALLBACK, PROVIDER_CALLBACK, RAUTHY, SMS, OTHER }

	private static final int MAX_PROBES = 20;
	private static final long PROBE_INTERVAL_MS = 250;
	private static final String LOGIN_PROBE = "(function(){return " +
		"document.querySelector('form#form[action=\"/medic/login\"] button#login-sso')" +
		"&&document.querySelector('input#user[name=\"user\"]')?'login':''})()";
	private static final String RETURN_PROBE = "(function(){return " +
		"document.querySelector('app-root > div.app-root.bootstrapped')" +
		"&&!document.querySelector('#login-sso')?'complete':''})()";
	// Rauthy builds the upstream-provider control's name/aria-label from the
	// configured provider name ("Login: <name>"), which has changed case and
	// wording before. Match the provider by a case-insensitive substring of its
	// name instead of an exact, brittle string.
	private static final String FIND_PROVIDER = "var buttons=document.querySelectorAll(" +
		"'button[type=\"button\"]');var button=null;for(var i=0;i<buttons.length;i++){" +
		"var label=buttons[i].getAttribute('name')||'';" +
		"if(label.toLowerCase().indexOf('fairvoice')>-1){button=buttons[i];break;}}";
	private static final String RAUTHY_PROBE = "(function(){" + FIND_PROVIDER +
		"return button?'rauthy':''})()";
	private static final String SMS_PROBE = "(function(){if(document.querySelector('p.error')" +
		"&&document.querySelector('input[name=\"otp\"]'))return 'error';" +
		"if(document.querySelector('form[action=\"/sms-idp/login/verify\"] input[name=\"otp\"]'))" +
		"return 'code';" +
		"return document.querySelector('form[action=\"/sms-idp/login/start\"] input[name=\"identity\"]')" +
		"?'phone':''})()";
	private static final String CLICK_SSO = "(function(){var button=" +
		"document.querySelector('form#form[action=\"/medic/login\"] button#login-sso');" +
		"if(!button)return 'missing';button.click();return 'clicked'})()";
	private static final String CLICK_PROVIDER = "(function(){" + FIND_PROVIDER +
		"if(!button)return 'missing';button.click();return 'clicked'})()";

	private State state = State.IDLE;
	private long navigationId;
	private long attemptId;
	private long lastLoginNavigationId = -1;
	private long phoneFormNavigationId = -1;
	private long codeFormNavigationId = -1;
	private String currentUrl;
	private WebView codeFormView;
	private boolean destroyed;
	private boolean resetAvailable;
	private boolean choosingLogin;
	private boolean automaticLogin;
	private boolean manualLogin;
	private WebView loginView;
	private boolean phoneSubmitted;
	private boolean codeSubmitted;
	private Presentation presentation = Presentation.HIDDEN;
	private PresentationListener presentationListener;
	private final Set<String> actions = new HashSet<>();
	private PhoneFormListener phoneFormListener;
	private FairvoiceSmsRetriever smsRetriever;

	void setPhoneFormListener(PhoneFormListener listener) { phoneFormListener = listener; }
	void setSmsRetriever(FairvoiceSmsRetriever retriever) { smsRetriever = retriever; }

	void setPresentationListener(PresentationListener listener) {
		presentationListener = listener;
		if (listener != null) { listener.onPresentationChanged(presentation, navigationId, attemptId); }
	}

	private void present(Presentation next) {
		presentation = next;
		if (presentationListener != null) {
			presentationListener.onPresentationChanged(next, navigationId, attemptId);
		}
	}

	private void fallback() {
		automaticLogin = false;
		state = State.MANUAL_FALLBACK;
		if (smsRetriever != null) { smsRetriever.stop(); }
		present(Presentation.FALLBACK);
	}

	boolean isResetAvailable() { return resetAvailable; }

	State getState() { return state; }
	long getNavigationId() { return navigationId; }
	long getAttemptId() { return attemptId; }

	void onNavigationStarted(String url) {
		if (destroyed) { return; }
		if (smsRetriever != null && (!isSmsPath(url, "/sms-idp/authorize", "/sms-idp/login/start")
			&& !isSmsPath(url, "/sms-idp/login/verify", "/sms-idp/login/verify")
			|| ((state == State.AWAITING_SMS || state == State.CODE_ENTRY)
				&& isSmsPath(url, "/sms-idp/authorize", "/sms-idp/authorize")))) {
			smsRetriever.stop();
		}
		if (phoneFormListener != null) { phoneFormListener.onPhoneFormLeft(); }
		navigationId++;
		currentUrl = url;
		Page page = pageFor(url);
		// Recovery is available throughout the providers, even on pages that the
		// automation does not recognize (for example a different SMS code route).
		resetAvailable = isLoginProvider(url)
			|| (page != Page.OTHER && (page != Page.CHT_RETURN || resetAvailable));
		actions.clear();
		phoneFormNavigationId = -1;
		codeFormNavigationId = -1;
		codeFormView = null;
		if (pageFor(url) == Page.CHT_LOGIN) {
			loginView = null;
			if (!manualLogin && !automaticLogin) {
				choosingLogin = true;
				present(Presentation.CHOICE);
			} else if (automaticLogin) {
				present(Presentation.SIGNING_IN);
			} else {
				present(Presentation.FALLBACK);
			}
		} else if (manualLogin || state == State.MANUAL_FALLBACK) {
			present(Presentation.FALLBACK);
		} else if (state != State.IDLE && state != State.COMPLETE && state != State.MANUAL_FALLBACK) {
			present(state == State.AWAITING_SMS || state == State.CODE_ENTRY
				? Presentation.SIGNING_IN : state == State.PHONE_ENTRY
				? Presentation.REQUESTING_CODE : Presentation.PREPARING);
		} else {
			present(Presentation.HIDDEN);
		}
	}

	void onPageReady(WebView view, String url) {
		if (Looper.myLooper() != Looper.getMainLooper()) {
			view.post(() -> onPageReady(view, url));
			return;
		}
		if (destroyed || currentUrl == null || (!currentUrl.equals(url)
			&& !isSameReturnDocument(currentUrl, url))) { return; }
		Page page = pageFor(url);
		if (manualLogin && page != Page.CHT_RETURN) { return; }
		if (page == Page.CHT_LOGIN && choosingLogin) {
			loginView = view;
			return;
		}
		// Provider callbacks render briefly while their scripts redirect back to CHT.
		if (page == Page.CHT_CALLBACK || page == Page.PROVIDER_CALLBACK) { return; }
		if (page == Page.OTHER || (state == State.IDLE && page != Page.CHT_LOGIN)) {
			if (presentation != Presentation.HIDDEN && state != State.COMPLETE && state != State.MANUAL_FALLBACK) {
				fallback();
			}
			return;
		}
		if (page == Page.CHT_RETURN && state == State.IDLE) { return; }
		if (state == State.MANUAL_FALLBACK && page != Page.CHT_LOGIN && page != Page.CHT_RETURN) {
			return;
		}
		probe(view, url, page, navigationId, attemptId, 0);
	}

	void startAutomaticLogin(WebView view) {
		if (destroyed || !choosingLogin || pageFor(currentUrl) != Page.CHT_LOGIN) { return; }
		choosingLogin = false;
		automaticLogin = true;
		present(Presentation.PREPARING);
		if (loginView != null) { onPageReady(view, currentUrl); }
	}

	void chooseManualLogin() {
		if (destroyed || !choosingLogin) { return; }
		manualLogin = true;
		choosingLogin = false;
		loginView = null;
		cancel();
	}

	private void probe(WebView view, String url, Page page, long navigation, long attempt, int count) {
		if (!isProbeCurrent(view, url, page, navigation, attempt)) { return; }
		String script = page == Page.CHT_LOGIN ? LOGIN_PROBE : page == Page.CHT_RETURN
			? RETURN_PROBE : page == Page.RAUTHY ? RAUTHY_PROBE : SMS_PROBE;
		view.evaluateJavascript(script, result -> {
			if (!isProbeCurrent(view, url, page, navigation, attempt)) { return; }
			String match = decode(result);
			if (page == Page.SMS && (("phone".equals(match)
				&& !isSmsPath(url, "/sms-idp/authorize", "/sms-idp/login/start"))
				|| ("code".equals(match)
				&& !isSmsPath(url, "/sms-idp/login/start", "/sms-idp/login/verify")))) {
				match = "";
			}
			if (accept(page, match)) {
				actOnReadyPage(view, url, page, match, navigationId, attemptId);
				return;
			}
			if (count + 1 < MAX_PROBES) {
				view.postDelayed(() -> probe(view, url, page, navigation, attempt, count + 1), PROBE_INTERVAL_MS);
			} else if (state != State.COMPLETE) {
				fallback();
				log(this, "Fairvoice login: expected page element unavailable");
			}
		});
	}

	private void actOnReadyPage(WebView view, String url, Page page, String match,
		long navigation, long attempt) {
		if (page == Page.CHT_LOGIN && "login".equals(match)) {
			runScriptOnce(view, url, page, State.CHT_LOGIN,
				"sso", CLICK_SSO, "clicked");
		} else if (page == Page.RAUTHY && "rauthy".equals(match)) {
			runScriptOnce(view, url, page, State.RAUTHY_SELECTION,
				"provider", CLICK_PROVIDER, "clicked");
		} else if (page == Page.SMS && "phone".equals(match) && state == State.PHONE_ENTRY && !phoneSubmitted) {
			phoneFormNavigationId = navigation;
			present(Presentation.PHONE_READY);
			if (phoneFormListener != null) {
				runOnce(State.PHONE_ENTRY, navigation, attempt, "phone-hint",
					() -> phoneFormListener.onPhoneFormReady(view, navigation, attempt));
			}
		} else if (page == Page.SMS && "code".equals(match) && state == State.AWAITING_SMS) {
			codeFormNavigationId = navigation;
			codeFormView = view;
			if (!codeSubmitted) { present(Presentation.CODE_READY); }
			if (smsRetriever != null && smsRetriever.hasCode(attempt)) {
				onCodeAvailable(navigation, attempt);
			}
		} else if (state == State.COMPLETE) {
			present(Presentation.COMPLETE);
		}
	}

	/** Submit only after the user has reviewed the number for this phone form. */
	boolean submitPhoneNumber(WebView view, String number) {
		if (Looper.myLooper() != Looper.getMainLooper() || number == null
			|| !isPhoneFormCurrent(view, navigationId, attemptId)) { return false; }
		String script = fillAndSubmit("/sms-idp/login/start", "identity", number);
		return runScriptOnce(view, currentUrl, Page.SMS, State.PHONE_ENTRY,
			"phone", script, "submitted");
	}

	boolean isPhoneFormCurrent(WebView view, long navigation, long attempt) {
		return phoneFormNavigationId == navigationId && state == State.PHONE_ENTRY
			&& isCurrent(view, currentUrl, navigation, attempt)
			&& isSmsPath(currentUrl, "/sms-idp/authorize", "/sms-idp/login/start");
	}

	/** Called only after a code has been received for this attempt. */
	boolean submitCode(WebView view, String code) {
		if (Looper.myLooper() != Looper.getMainLooper() || code == null
			|| codeFormNavigationId != navigationId
			|| !isCurrent(view, currentUrl, navigationId, attemptId)
			|| !isSmsPath(currentUrl, "/sms-idp/login/start", "/sms-idp/login/verify")
			|| state != State.CODE_ENTRY) { return false; }
		String script = fillAndSubmit("/sms-idp/login/verify", "otp", code);
		return runScriptOnce(view, currentUrl, Page.SMS, State.CODE_ENTRY,
			"code", script, "submitted");
	}

	private static String fillAndSubmit(String action, String name, String value) {
		return "(function(){var form=document.querySelector('form[action=\"" + action + "\"]');" +
			"var input=form&&form.querySelector('input[name=\"" + name + "\"]');" +
			"var button=form&&form.querySelector('button[type=\"submit\"]');" +
			"if(!input||!button)return 'missing';" +
			"input.value=" + JSONObject.quote(value)
				.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ";" +
			"input.dispatchEvent(new Event('input',{bubbles:true}));" +
			"input.dispatchEvent(new Event('change',{bubbles:true}));" +
			"button.click();return 'submitted'})()";
	}

	private boolean runScriptOnce(WebView view, String url, Page page, State expected,
		String action, String script, String success) {
		long navigation = navigationId;
		long attempt = attemptId;
		if (!isCurrent(view, url, navigation, attempt) || pageFor(url) != page) { return false; }
		return runOnce(expected, navigation, attempt, action, () -> {
			if ("phone".equals(action)) {
				phoneSubmitted = true;
				present(Presentation.REQUESTING_CODE);
			} else if ("code".equals(action)) {
				codeSubmitted = true;
				present(Presentation.SIGNING_IN);
			} else { present(Presentation.PREPARING); }
			view.evaluateJavascript(script, result -> {
				if (!isCurrent(view, url, navigation, attempt) || state != expected) { return; }
				if (!success.equals(decode(result))) {
					fallback();
					log(this, "Fairvoice login: %s action unavailable", action);
				}
			});
		});
	}

	private static boolean isSmsPath(String url, String first, String second) {
		if (pageFor(url) != Page.SMS) { return false; }
		String path = Uri.parse(url).getPath();
		return first.equals(path) || second.equals(path);
	}

	private boolean isCurrent(WebView view, String url, long navigation, long attempt) {
		return !destroyed && url != null && navigationId == navigation && attemptId == attempt
			&& url.equals(currentUrl) && url.equals(view.getUrl());
	}

	/** Angular's hash routing changes the return URL without replacing its document. */
	private boolean isProbeCurrent(WebView view, String url, Page page, long navigation, long attempt) {
		if (page != Page.CHT_RETURN) { return isCurrent(view, url, navigation, attempt); }
		return !destroyed && navigationId == navigation && attemptId == attempt
			&& isSameReturnDocument(url, currentUrl) && isSameReturnDocument(url, view.getUrl());
	}

	private static boolean isSameReturnDocument(String first, String second) {
		return pageFor(first) == Page.CHT_RETURN && pageFor(second) == Page.CHT_RETURN
			&& Uri.parse(first).buildUpon().fragment(null).build()
				.equals(Uri.parse(second).buildUpon().fragment(null).build());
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
			phoneSubmitted = false;
			codeSubmitted = false;
			state = State.CHT_LOGIN;
			return true;
		}
		if (page == Page.RAUTHY && "rauthy".equals(match) && state == State.RAUTHY_SELECTION) {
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
		if (state == State.PHONE_ENTRY && page == Page.SMS && "phone".equals(match)
			&& !phoneSubmitted) {
			return true;
		}
		if (state == State.PHONE_ENTRY && page == Page.SMS && "code".equals(match)) {
			state = State.AWAITING_SMS;
			return true;
		}
		if ((state == State.AWAITING_SMS || state == State.CODE_ENTRY)
			&& page == Page.SMS && "code".equals(match)) {
			return true;
		}
		if (page == Page.SMS && "error".equals(match)) {
			fallback();
			return true;
		}
		if (page == Page.CHT_RETURN && "complete".equals(match)) {
			state = State.COMPLETE;
			resetAvailable = false;
			automaticLogin = false;
			manualLogin = false;
			if (smsRetriever != null) { smsRetriever.stop(); }
			actions.clear();
			return true;
		}
		return false;
	}

	/** Reserve an action once for the current page and attempt. */
	boolean runOnce(State expected, long navigation, long attempt, String action, Runnable work) {
		if (destroyed || state != expected || navigationId != navigation || attemptId != attempt
			|| !actions.add(action)) { return false; }
		work.run();
		return true;
	}

	void onCodeAvailable(long navigation, long attempt) {
		if (!destroyed && state == State.AWAITING_SMS && navigationId == navigation && attemptId == attempt
			&& codeFormNavigationId == navigation && codeFormView != null) {
			state = State.CODE_ENTRY;
			String code = smsRetriever == null ? null : smsRetriever.takeCode(attempt);
			if (code != null) {
				submitCode(codeFormView, code);
			}
		}
	}

	/** Only failures for the current document may release its login overlay. */
	void onLoadFailed(String url) {
		if (!destroyed && url != null && url.equals(currentUrl)) { cancel(); }
	}

	void cancel() {
		automaticLogin = false;
		choosingLogin = false;
		loginView = null;
		if (smsRetriever != null) { smsRetriever.stop(); }
		if (phoneFormListener != null) { phoneFormListener.onPhoneFormLeft(); }
		navigationId++;
		currentUrl = null;
		actions.clear();
		phoneSubmitted = false;
		phoneFormNavigationId = -1;
		codeFormNavigationId = -1;
		codeFormView = null;
		codeSubmitted = false;
		state = State.MANUAL_FALLBACK;
		present(Presentation.FALLBACK);
	}

	/** Abandon pending work and return to the manual/automatic choice. */
	void resetLogin(WebView view) {
		if (destroyed || !resetAvailable) { return; }
		cancel();
		attemptId++;
		manualLogin = false;
		state = State.IDLE;
		lastLoginNavigationId = -1;
		view.stopLoading();
		String url = "https://cht-staging.fairvoice.net/medic/login";
		onNavigationStarted(url);
		view.loadUrl(url);
	}

	void destroy() {
		cancel();
		destroyed = true;
		presentationListener = null;
	}

	private static Page pageFor(String url) {
		if (url == null) { return Page.OTHER; }
		Uri uri = Uri.parse(url);
		if (!"https".equals(uri.getScheme()) || uri.getPort() != -1) { return Page.OTHER; }
		String path = uri.getPath();
		if ("cht-staging.fairvoice.net".equals(uri.getHost())) {
			if ("/medic/login".equals(path)) { return Page.CHT_LOGIN; }
			if ("/".equals(path)) { return Page.CHT_RETURN; }
			if ("/medic/login/oidc".equals(path)) { return Page.CHT_CALLBACK; }
		} else if ("auth.fairvoice.net".equals(uri.getHost())) {
			if ("/auth/v1/oidc/authorize".equals(path)) { return Page.RAUTHY; }
			if ("/auth/v1/providers/callback".equals(path)) { return Page.PROVIDER_CALLBACK; }
		} else if ("sms-idp.fairvoice.net".equals(uri.getHost())
			&& ("/sms-idp/authorize".equals(path) || "/sms-idp/login/start".equals(path)
				|| "/sms-idp/login/verify".equals(path))) {
			return Page.SMS;
		}
		return Page.OTHER;
	}

	private static boolean isLoginProvider(String url) {
		if (url == null) { return false; }
		Uri uri = Uri.parse(url);
		return "https".equals(uri.getScheme()) && uri.getPort() == -1
			&& ("auth.fairvoice.net".equals(uri.getHost())
				|| "sms-idp.fairvoice.net".equals(uri.getHost()));
	}
}
