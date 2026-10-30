package org.medicmobile.webapp.mobile;

import android.content.SharedPreferences;
import android.net.Uri;

/** Stores only the chosen destination and method; authentication stays in origin-scoped web data. */
final class RoutedSettingsStore extends BrandedSettingsStore {
	private final SharedPreferences preferences;
	final LoginRouting routing;

	RoutedSettingsStore(SharedPreferences preferences, LoginRouting routing) {
		super(preferences, routing.manual.origin);
		this.preferences = preferences;
		this.routing = routing;
		if (!hasSelection()) { clearSelection(); }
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

	void markAuthenticated() { preferences.edit().putBoolean("login-pending", false).apply(); }

	void select(LoginRouting.Backend backend, boolean automatic) {
		if (routing.backend(backend.id) != backend || (automatic ? backend.provider == null : backend != routing.manual)) {
			throw new IllegalArgumentException("Invalid login selection");
		}
		preferences.edit().putString("login-backend", backend.id)
			.putString("login-method", automatic ? "automatic" : "manual").putBoolean("login-pending", true)
			.remove("last-url").remove("last-url-time-ms").apply();
	}

	void clearSelection() {
		preferences.edit().remove("login-backend").remove("login-method").remove("login-pending")
			.remove("last-url").remove("last-url-time-ms").apply();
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
