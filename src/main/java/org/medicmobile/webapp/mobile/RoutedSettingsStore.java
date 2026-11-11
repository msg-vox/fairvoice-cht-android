package org.medicmobile.webapp.mobile;

import android.content.SharedPreferences;
import android.net.Uri;

/** Binds a chosen destination and method to a routing snapshot; authentication stays in origin-scoped web data. */
final class RoutedSettingsStore extends BrandedSettingsStore {
	private final SharedPreferences preferences;
	final LoginRouting routing;

	RoutedSettingsStore(SharedPreferences preferences, LoginRouting routing) {
		this(preferences, routing, true);
	}

	RoutedSettingsStore(SharedPreferences preferences, LoginRouting routing, boolean restore) {
		super(preferences, routing.manual.origin);
		this.preferences = preferences;
		this.routing = restore ? savedRouting(preferences, routing) : routing;
		if (restore && !hasSelection()) { clearSelection(); }
	}

	RoutedSettingsStore forAttempt(LoginRouting snapshot) {
		return new RoutedSettingsStore(preferences, snapshot, false);
	}

	private static LoginRouting savedRouting(SharedPreferences preferences, LoginRouting fallback) {
		String saved = preferences.getString("login-session-routing", null);
		if (saved == null) { return fallback; }
		try { return LoginRouting.parseJson(saved); }
		catch (IllegalArgumentException exception) { return fallback; }
	}

	static RoutedSettingsStore dynamic(SharedPreferences preferences) {
		String saved = preferences.getString("login-session-routing", null);
		if (saved == null) { return null; }
		LoginRouting routing;
		try { routing = LoginRouting.parseJson(saved); }
		catch (IllegalArgumentException exception) { return null; }
		RoutedSettingsStore store = new RoutedSettingsStore(preferences, routing);
		return store.hasSelection() ? store : null;
	}

	boolean hasSelection() {
		LoginRouting.Backend backend = routing.backend(get("login-backend"));
		String method = get("login-method");
		return backend != null && (("manual".equals(method) && backend == routing.manual)
			|| ("automatic".equals(method) && backend.provider != null));
	}

	LoginRouting.Backend selected() {
		return hasSelection() ? routing.backend(get("login-backend")) : routing.manual;
	}

	boolean isLoginPending() { return preferences.getBoolean("login-pending", false); }

	void markAuthenticated() {
		if (!preferences.edit().putBoolean("login-pending", false).commit()) {
			throw new IllegalStateException("Failed to save login completion");
		}
	}

	void select(LoginRouting.Backend backend, boolean automatic) {
		if (routing.backend(backend.id) != backend || (automatic ? backend.provider == null : backend != routing.manual)) {
			throw new IllegalArgumentException("Invalid login selection");
		}
		if (!preferences.edit().putString("login-backend", backend.id)
			.putString("login-session-routing", routing.toJson())
			.putString("login-method", automatic ? "automatic" : "manual").putBoolean("login-pending", true)
			.remove("last-url").remove("last-url-time-ms").commit()) {
			throw new IllegalStateException("Failed to save login selection");
		}
	}

	void clearSelection() {
		if (!preferences.edit().remove("login-session-routing").remove("login-backend").remove("login-method").remove("login-pending")
			.remove("last-url").remove("last-url-time-ms").commit()) {
			throw new IllegalStateException("Failed to save login selection");
		}
	}

	@Override public String getAppUrl() { return selected().origin; }

	@Override public String getUrlToLoad(Uri url) {
		if (!hasSelection()) { return routing.manual.loginUrl(); }
		return url != null && isApplicationUrl(url.toString()) ? url.toString() : getAppUrl();
	}

	boolean isApplicationUrl(String url) {
		if (!LoginRouting.hasOrigin(url, getAppUrl())) { return false; }
		String path = Uri.parse(url).getPath();
		return path != null && !path.startsWith("/medic/login") && !path.startsWith("/medic/logout");
	}

	@Override String getLastUrl() {
		String url = super.getLastUrl();
		return hasSelection() && !isLoginPending() && isApplicationUrl(url) ? url : null;
	}

	@Override void setLastUrl(String url) throws SettingsException {
		if (hasSelection() && !isLoginPending() && isApplicationUrl(url)) { super.setLastUrl(url); }
	}
}
