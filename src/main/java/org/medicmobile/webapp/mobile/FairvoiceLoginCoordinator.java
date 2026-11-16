package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.log;
import static org.medicmobile.webapp.mobile.MedicLog.trace;

import android.net.Uri;
import android.os.Looper;
import android.os.Handler;
import android.webkit.CookieManager;
import android.webkit.WebView;

import org.medicmobile.webapp.mobile.FairvoiceLoginPageAdapter.Page;
import org.json.JSONTokener;

import java.util.HashSet;
import java.util.Set;

/** Tracks and drives the visible Fairvoice login flow. */
final class FairvoiceLoginCoordinator {
	interface PhoneFormListener {
		void onPhoneFormReady(WebView view, long navigation, long attempt);
		void onPhoneFormLeft();
	}
	enum State { PRE_AUTH_PHONE, IDLE, CHT_LOGIN, RAUTHY_SELECTION, PHONE_ENTRY, AWAITING_SMS,
		CODE_ENTRY, COMPLETE, NAVIGATION_ERROR, MANUAL_FALLBACK }

	/** UI intent is separate from authentication state: forms can be submitting. */
	enum Presentation { ROUTING_LOADING, ROUTING_ERROR, ERROR, NUMBER_ENTRY, CHOICE, HIDDEN, PREPARING, REQUESTING_CODE, PHONE_READY, CODE_READY, SIGNING_IN, COMPLETE, FALLBACK }
	interface PresentationListener {
		void onPresentationChanged(Presentation presentation, long navigation, long attempt);
	}

	enum Mode { PHONE, PROVIDER, MANUAL }
	private Mode mode = Mode.PROVIDER;
	Mode getMode() { return mode; }

	private static final int MAX_PROBES = 20;
	private static final long PROBE_INTERVAL_MS = 250;

	private RoutedSettingsStore settings;
	interface Preparation { LoginRoutingRepository.Subscription refresh(java.util.function.Consumer<LoginRouting> callback); }
	private Preparation preparation;
	private LoginRoutingRepository.Subscription preparationSubscription;
	private boolean preparing;
	private boolean preparationFailed;
	private boolean attemptPrepared;
	private long preparationGeneration;

	void setPreparation(Preparation preparation, boolean startupValidated) {
		this.preparation = preparation;
		attemptPrepared = startupValidated;
	}

	RoutedSettingsStore settings() { return settings; }

	void retryPreparation() {
		if (preparationFailed && activeView != null) { prepareLogin(activeView); }
	}

	private void prepareLogin(WebView view) {
		cancel();
		activeView = view;
		view.stopLoading();
		mode = Mode.PROVIDER;
		state = State.IDLE;
		if (preparation == null || attemptPrepared) { showPhoneEntry(); return; }
		preparing = true;
		preparationFailed = false;
		long generation = ++preparationGeneration;
		present(Presentation.ROUTING_LOADING);
		preparationSubscription = preparation.refresh(snapshot -> {
			if (destroyed || generation != preparationGeneration) { return; }
			preparationSubscription = null;
			preparing = false;
			if (snapshot == null) {
				preparationFailed = true;
				present(Presentation.ROUTING_ERROR);
				return;
			}
			settings = settings.forAttempt(snapshot);
			attemptPrepared = true;
			backend = snapshot.manual;
			if (backendNavigationListener != null) { backendNavigationListener.run(); }
			showPhoneEntry();
		});
	}

	private void showPhoneEntry() {
		mode = Mode.PROVIDER;
		startAutomaticLogin(activeView);
	}
	private LoginRouting.Backend backend;
	private WebView activeView;
	private String confirmedNumber;
	private boolean clearHistory;
	private Runnable backendNavigationListener;

	FairvoiceLoginCoordinator(RoutedSettingsStore settings) {
		this.settings = settings;
		backend = settings.selected();
	}


	String providerScript(boolean click) { return adapter().providerScript(click); }

	private FairvoiceLoginPageAdapter adapter() { return new FairvoiceLoginPageAdapter(backend); }

	private FairvoiceLoginPageAdapter.Page pageFor(String url) { return adapter().pageFor(url); }

	void setBackendNavigationListener(Runnable listener) { backendNavigationListener = listener; }

	boolean initialize(WebView view) {
		activeView = view;
		if (settings.hasSelection() && !settings.isLoginPending()) { return false; }
		if (preparation != null) { prepareLogin(view); return true; }
		settings.clearSelection();
		backend = settings.routing.manual;
		if (backendNavigationListener != null) { backendNavigationListener.run(); }
		showPhoneEntry();
		return true;
	}

	boolean isPreparationBlocked() { return preparing || preparationFailed; }

	boolean requiresFreshProviderLogin() { return confirmedNumber != null && state != State.COMPLETE; }

	boolean isPreAuthCurrent(long navigation, long attempt) {
		return !destroyed && state == State.PRE_AUTH_PHONE && navigationId == navigation && attemptId == attempt;
	}

	boolean confirmNumber(WebView view, String number) {
		if (!isPreAuthCurrent(navigationId, attemptId)) { return false; }
		LoginRouting.Backend destination = settings.routing.resolve(number);
		if (destination == null) { return false; }
		confirmedNumber = number;
		state = State.CHT_LOGIN;
		selectAndNavigate(view, destination, true);
		return true;
	}

	private void selectAndNavigate(WebView view, LoginRouting.Backend destination, boolean automatic) {
		settings.select(destination, automatic);
		backend = destination;
		if (backendNavigationListener != null) { backendNavigationListener.run(); }
		activeView = view;
		view.stopLoading();
		// CHT's login script honors this cookie instead of immediately restoring an old account.
		android.webkit.CookieManager.getInstance().setCookie(backend.origin, "login=force; Path=/; Secure; SameSite=Lax");
		clearHistory = true;
		onNavigationStarted(backend.loginUrl());
		view.loadUrl(backend.loginUrl());
	}

	private State state = State.IDLE;
	private long navigationId;
	private long readyNavigationId = -1;
	private long attemptId;
	private long lastLoginNavigationId = -1;
	private long phoneFormNavigationId = -1;
	private long codeFormNavigationId = -1;
	private String currentUrl;
	private WebView codeFormView;
	private boolean destroyed;
	private boolean resetAvailable;

	private WebView loginView;
	private boolean phoneSubmitted;
	private boolean codeSubmitted;
	private Presentation presentation = Presentation.HIDDEN;
	private PresentationListener presentationListener;
	private final Set<String> actions = new HashSet<>();
	private PhoneFormListener phoneFormListener;
	private FairvoiceSmsRetriever smsRetriever;

	private final Handler handler = new Handler(Looper.getMainLooper());
	private Runnable smsTimeout;
	private Runnable progressTimeout;

	void onSmsListening(long attempt) {
		if (destroyed || attempt != attemptId) { return; }
		stopSmsTimeout();
		smsTimeout = () -> onSmsUnavailable(attempt, null);
		handler.postDelayed(smsTimeout, 5 * 60 * 1000L);
	}

	void onSmsUnavailable(long attempt, FairvoiceSmsRetriever.StartCallback ready) {
		if (destroyed || attempt != attemptId) { return; }
		stopSmsTimeout();
		if (mode != Mode.PHONE || state == State.COMPLETE) { return; }
		if (smsRetriever != null) { smsRetriever.stop(); }
		if (ready != null) { ready.onReady(); }
		else if (codeFormView != null && (state == State.AWAITING_SMS || state == State.CODE_ENTRY)) {
			present(Presentation.CODE_READY);
		}
	}

	private void stopSmsTimeout() {
		if (smsTimeout != null) { handler.removeCallbacks(smsTimeout); smsTimeout = null; }
	}

	void setPhoneFormListener(PhoneFormListener listener) { phoneFormListener = listener; }
	void setSmsRetriever(FairvoiceSmsRetriever retriever) { smsRetriever = retriever; }

	void setPresentationListener(PresentationListener listener) {
		presentationListener = listener;
		if (listener != null) { listener.onPresentationChanged(presentation, navigationId, attemptId); }
	}

	private void present(Presentation next) {
		boolean progress = next == Presentation.PREPARING || next == Presentation.REQUESTING_CODE
			|| next == Presentation.SIGNING_IN;
		if (!progress && progressTimeout != null) {
			handler.removeCallbacks(progressTimeout);
			progressTimeout = null;
		} else if (progress && progressTimeout == null) {
			progressTimeout = () -> { progressTimeout = null; fallback(); };
			handler.postDelayed(progressTimeout, 30_000);
		}
		presentation = next;
		if (presentationListener != null) {
			presentationListener.onPresentationChanged(next, navigationId, attemptId);
		}
	}

	private void fallback() {
		if (readyNavigationId == navigationId
			&& (isLoginProvider(currentUrl) || pageFor(currentUrl) == Page.CHT_LOGIN)) {
			// Keep the selected origin and its usable form; only automatic assistance ends.
			attemptId++;
			mode = Mode.PROVIDER;
			stopSmsTimeout();
			if (smsRetriever != null) { smsRetriever.stop(); }
			present(Presentation.FALLBACK);
		} else { navigationError(); }
	}

	private void navigationError() {
		cancel();
		if (activeView != null) { activeView.stopLoading(); }
		state = State.NAVIGATION_ERROR;
		present(Presentation.ERROR);
	}

	void retryLogin() {
		if (destroyed || state != State.NAVIGATION_ERROR || activeView == null) { return; }
		attemptPrepared = false;
		prepareLogin(activeView);
	}

	boolean isResetAvailable() { return resetAvailable; }

	State getState() { return state; }
	long getNavigationId() { return navigationId; }
	long getAttemptId() { return attemptId; }

	void onNavigationStarted(String url) {
		if (destroyed || preparing || preparationFailed || state == State.NAVIGATION_ERROR || state == State.PRE_AUTH_PHONE || (mode == Mode.PROVIDER && "about:blank".equals(url))) { return; }
		if (smsRetriever != null && (!isSmsPath(url, "authorize", "login/start")
			&& !isSmsPath(url, "login/verify", "login/verify")
			|| ((state == State.AWAITING_SMS || state == State.CODE_ENTRY)
				&& isSmsPath(url, "authorize", "authorize")))) {
			smsRetriever.stop();
			stopSmsTimeout();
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
			if (preparation != null && !attemptPrepared) {
				if (activeView != null) { prepareLogin(activeView); }
				return;
			}
			if (state == State.COMPLETE) { state = State.IDLE; }
			loginView = null;
			if (mode == Mode.PROVIDER && state != State.IDLE && state != State.COMPLETE) {
				present(Presentation.FALLBACK);
			} else if (mode == Mode.PROVIDER) {
				if (activeView != null) { showPhoneEntry(); }
				else { present(Presentation.NUMBER_ENTRY); }
			} else if (mode == Mode.PHONE) {
				present(Presentation.SIGNING_IN);
			} else {
				present(Presentation.FALLBACK);
			}
		} else if (page == Page.CHT_RETURN && state != State.IDLE && state != State.COMPLETE) {
			present(Presentation.SIGNING_IN);
		} else if (mode == Mode.MANUAL || (mode == Mode.PROVIDER && state != State.IDLE)
			|| state == State.MANUAL_FALLBACK) {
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
		if (destroyed || preparing || preparationFailed || state == State.NAVIGATION_ERROR || state == State.PRE_AUTH_PHONE || currentUrl == null || (!currentUrl.equals(url)
			&& !isSameReturnDocument(currentUrl, url))) { return; }
		activeView = view;
		readyNavigationId = navigationId;
		if (clearHistory) { view.clearHistory(); clearHistory = false; }
		Page page = pageFor(url);
		if ((mode == Mode.MANUAL || (mode == Mode.PROVIDER && state != State.IDLE))
			&& page != Page.CHT_RETURN) { return; }
		if (page == Page.CHT_LOGIN && mode == Mode.PROVIDER) {
			loginView = view;
			showPhoneEntry();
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
		if (destroyed || preparing || preparationFailed || mode != Mode.PROVIDER) { return; }
		view.stopLoading();
		activeView = view;
		mode = Mode.PHONE;
		attemptId++;
		phoneSubmitted = false;
		codeSubmitted = false;
		state = State.PRE_AUTH_PHONE;
		resetAvailable = true;
		present(Presentation.NUMBER_ENTRY);
		if (phoneFormListener != null) { phoneFormListener.onPhoneFormReady(view, navigationId, attemptId); }
	}

	void chooseManualLogin() {
		if (destroyed || preparing || preparationFailed || (preparation != null && !attemptPrepared)) { return; }
		WebView view = activeView != null ? activeView : loginView;
		cancel();
		mode = Mode.MANUAL;
		if (view != null) { selectAndNavigate(view, settings.routing.manual, false); }
	}

	private void probe(WebView view, String url, Page page, long navigation, long attempt, int count) {
		if (!isProbeCurrent(view, url, page, navigation, attempt)) { return; }
		String script = page == Page.CHT_LOGIN ? FairvoiceLoginPageAdapter.LOGIN_PROBE : page == Page.CHT_RETURN
			? FairvoiceLoginPageAdapter.RETURN_PROBE : page == Page.RAUTHY ? providerScript(false) : adapter().smsProbe();
		view.evaluateJavascript(script, result -> {
			if (!isProbeCurrent(view, url, page, navigation, attempt)) { return; }
			String match = decode(result);
			if (page == Page.SMS && "phone".equals(match) && phoneSubmitted) { return; }
			if (page == Page.SMS && (("phone".equals(match)
				&& !isSmsPath(url, "authorize", "login/start"))
				|| ("code".equals(match)
				&& !isSmsPath(url, "login/start", "login/verify")))) {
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
				"sso", FairvoiceLoginPageAdapter.CLICK_SSO, "clicked");
		} else if (page == Page.RAUTHY && "rauthy".equals(match)) {
			runScriptOnce(view, url, page, State.RAUTHY_SELECTION,
				"provider", providerScript(true), "clicked");
		} else if (page == Page.SMS && "phone".equals(match) && state == State.PHONE_ENTRY && !phoneSubmitted) {
			phoneFormNavigationId = navigation;
			present(Presentation.REQUESTING_CODE);
			if (confirmedNumber != null) {
				runOnce(State.PHONE_ENTRY, navigation, attempt, "phone-hint", () -> {
					Runnable submit = () -> {
						if (isPhoneFormCurrent(view, navigation, attempt)) { submitPhoneNumber(view, confirmedNumber); }
					};
					if (smsRetriever == null) { submit.run(); }
					else { smsRetriever.start(attempt, submit::run); }
				});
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
		String script = adapter().fillAndSubmit("login/start", "identity", number);
		return runScriptOnce(view, currentUrl, Page.SMS, State.PHONE_ENTRY,
			"phone", script, "submitted");
	}

	boolean isPhoneFormCurrent(WebView view, long navigation, long attempt) {
		return mode == Mode.PHONE && phoneFormNavigationId == navigationId && state == State.PHONE_ENTRY
			&& isCurrent(view, currentUrl, navigation, attempt)
			&& isSmsPath(currentUrl, "authorize", "login/start");
	}

	/** Called only after a code has been received for this attempt. */
	boolean submitCode(WebView view, String code) {
		if (mode != Mode.PHONE || Looper.myLooper() != Looper.getMainLooper() || code == null
			|| codeFormNavigationId != navigationId
			|| !isCurrent(view, currentUrl, navigationId, attemptId)
			|| !isSmsPath(currentUrl, "login/start", "login/verify")
			|| state != State.CODE_ENTRY) { return false; }
		String script = adapter().fillAndSubmit("login/verify", "otp", code);
		return runScriptOnce(view, currentUrl, Page.SMS, State.CODE_ENTRY,
			"code", script, "submitted");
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
					if ("phone".equals(action)) { phoneSubmitted = false; }
					fallback();
					log(this, "Fairvoice login: %s action unavailable", action);
				}
			});
		});
	}

	private boolean isSmsPath(String url, String first, String second) {
		if (pageFor(url) != Page.SMS) { return false; }
		String path = Uri.parse(url).getPath();
		return backend.smsPath(first).equals(path) || backend.smsPath(second).equals(path);
	}

	private boolean isCurrent(WebView view, String url, long navigation, long attempt) {
		return !destroyed && url != null && navigationId == navigation && attemptId == attempt
			&& url.equals(currentUrl) && url.equals(view.getUrl());
	}

	/** Angular's hash routing changes the return URL without replacing its document. */
	private boolean isProbeCurrent(WebView view, String url, Page page, long navigation, long attempt) {
		if (mode != Mode.PHONE && page != Page.CHT_RETURN) { return false; }
		if (page != Page.CHT_RETURN) { return isCurrent(view, url, navigation, attempt); }
		return !destroyed && navigationId == navigation && attemptId == attempt
			&& isSameReturnDocument(url, currentUrl) && isSameReturnDocument(url, view.getUrl());
	}

	private boolean isSameReturnDocument(String first, String second) {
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
			actions.clear();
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
			// A retained provider session must not silently authenticate a different phone/account.
			if (backend.provider != null && confirmedNumber != null && !phoneSubmitted) {
				navigationError();
				return true;
			}
			// Persist the browser session before recording that it can be resumed on startup.
			CookieManager.getInstance().flush();
			settings.markAuthenticated();
			trace(this, "Fairvoice login: session cookies persisted; login complete");
			attemptPrepared = false;
			state = State.COMPLETE;
			resetAvailable = false;
			mode = Mode.PROVIDER;
			confirmedNumber = null;
			stopSmsTimeout();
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
		if (!destroyed && mode == Mode.PHONE && attempt == attemptId) { stopSmsTimeout(); }
		if (!destroyed && mode == Mode.PHONE && state == State.AWAITING_SMS && navigationId == navigation && attemptId == attempt
			&& codeFormNavigationId == navigation && codeFormView != null) {
			state = State.CODE_ENTRY;
			String code = smsRetriever == null ? null : smsRetriever.takeCode(attempt);
			if (code != null) {
				submitCode(codeFormView, code);
			}
		}
	}

	/** Only failures for the current document may release its login overlay. */
	void onHttpError(String url, int status) {
		// Verification errors can return a client-error status with an editable code form.
		if ((status == 400 || status == 401 || status == 422)
			&& isSmsPath(url, "login/verify", "login/verify")) { return; }
		onLoadFailed(url);
	}

	boolean onLoadFailed(String url) {
		if (!destroyed && (state == State.PRE_AUTH_PHONE || state == State.NAVIGATION_ERROR
			|| preparing || preparationFailed)) { return true; }
		if (!destroyed && state != State.IDLE && state != State.COMPLETE
			&& url != null && url.equals(currentUrl)) {
			navigationError();
			return true;
		}
		return false;
	}

	void cancel() {
		stopSmsTimeout();
		preparationGeneration++;
		if (preparationSubscription != null) { preparationSubscription.cancel(); preparationSubscription = null; }
		preparing = false;
		preparationFailed = false;
		attemptId++;
		confirmedNumber = null;
		mode = Mode.PROVIDER;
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

	/** Clear the interrupted login and relaunch with a fresh browser after cookie removal. */
	void resetLogin(WebView view) {
		if (destroyed || !resetAvailable) { return; }
		// Retire this coordinator so late page, routing and SMS callbacks cannot revive it.
		destroy();
		resetAvailable = false;
		settings.clearSelection();
		FairvoiceLoginReset.restart(view);
	}

	void destroy() {
		cancel();
		destroyed = true;
		presentationListener = null;
	}


	boolean isLoginProvider(String url) {
		if (url == null) { return false; }
		Uri uri = Uri.parse(url);
		return "https".equals(uri.getScheme()) && uri.getPort() == -1
			&& (LoginRouting.hasOrigin(url, backend.authOrigin)
				|| LoginRouting.hasOrigin(url, backend.smsOrigin));
	}
}
