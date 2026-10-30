package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.net.Uri;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable, flavor-owned login destinations. An empty resource disables routing. */
final class LoginRouting {
	static final class Backend {
		final String id;
		final String origin;
		final String loginPath;
		final String provider;
		final String authOrigin;
		final String smsOrigin;

		Backend(String id, String origin, String loginPath, String provider, String authOrigin, String smsOrigin) {
			this.id = id;
			this.origin = checkedOrigin(origin);
			if (id == null || id.isEmpty() || loginPath == null || !loginPath.startsWith("/")
				|| loginPath.startsWith("//") || loginPath.contains("?") || loginPath.contains("#")) {
				throw new IllegalArgumentException("Invalid login destination");
			}
			this.loginPath = loginPath;
			this.provider = provider;
			this.authOrigin = authOrigin == null ? null : checkedOrigin(authOrigin);
			this.smsOrigin = smsOrigin == null ? null : checkedOrigin(smsOrigin);
		}

		String loginUrl() { return origin + loginPath; }
	}

	private final Map<String, Backend> backends;
	private final Map<String, String> routes;
	final Backend manual;

	private LoginRouting(Map<String, Backend> backends, Map<String, String> routes, String manualId) {
		this.backends = Collections.unmodifiableMap(new LinkedHashMap<>(backends));
		this.routes = Collections.unmodifiableMap(new LinkedHashMap<>(routes));
		manual = backends.get(manualId);
		if (manual == null || manual.provider != null) {
			throw new IllegalArgumentException("Manual backend must have no provider");
		}
		for (String id : routes.values()) {
			Backend backend = backends.get(id);
			if (backend == null || backend.provider == null || backend.provider.trim().isEmpty()
				|| backend.authOrigin == null || backend.smsOrigin == null) {
				throw new IllegalArgumentException("Automatic backend requires provider and authentication origins");
			}
		}
	}

	Backend backend(String id) { return backends.get(id); }

	Backend resolve(String number) {
		if (number == null || !number.equals(FairvoicePhoneNumbers.normalize(number, null))) { return null; }
		String region = FairvoicePhoneNumbers.regionOfInternationalNumber(number);
		return backends.get(routes.get(Integer.toString(FairvoicePhoneNumbers.callingCode(region))));
	}

	static LoginRouting load(Context context) {
		try (XmlResourceParser parser = context.getResources().getXml(R.xml.login_routing)) {
			return parse(parser);
		} catch (IOException | XmlPullParserException exception) {
			throw new IllegalArgumentException("Invalid login routing resource", exception);
		}
	}

	static LoginRouting parse(XmlPullParser parser) throws IOException, XmlPullParserException {
		Map<String, Backend> backends = new LinkedHashMap<>();
		Map<String, String> routes = new LinkedHashMap<>();
		String manualId = null;
		while (parser.next() != XmlPullParser.END_DOCUMENT) {
			if (parser.getEventType() != XmlPullParser.START_TAG) { continue; }
			switch (parser.getName()) {
				case "login-routing":
					manualId = parser.getAttributeValue(null, "manual");
					break;
				case "backend":
					Backend backend = new Backend(parser.getAttributeValue(null, "id"),
						parser.getAttributeValue(null, "origin"), parser.getAttributeValue(null, "loginPath"),
						parser.getAttributeValue(null, "provider"), parser.getAttributeValue(null, "authOrigin"),
						parser.getAttributeValue(null, "smsOrigin"));
					if (backends.put(backend.id, backend) != null) { throw new IllegalArgumentException("Duplicate backend"); }
					break;
				case "route":
					String code = parser.getAttributeValue(null, "callingCode");
					if (code == null || !code.matches("[1-9][0-9]{0,2}")
						|| routes.containsKey(code)) {
						throw new IllegalArgumentException("Invalid or duplicate calling code");
					}
					routes.put(code, parser.getAttributeValue(null, "backend"));
					break;
				default:
					throw new IllegalArgumentException("Unknown login routing element");
			}
		}
		if (manualId == null && backends.isEmpty() && routes.isEmpty()) { return null; }
		return new LoginRouting(backends, routes, manualId);
	}

	static boolean hasOrigin(String url, String origin) {
		if (url == null || origin == null) { return false; }
		Uri uri = Uri.parse(url);
		Uri expected = Uri.parse(origin);
		return "https".equals(uri.getScheme()) && uri.getUserInfo() == null
			&& expected.getHost().equals(uri.getHost()) && expected.getPort() == uri.getPort();
	}

	private static String checkedOrigin(String value) {
		if (value == null) { throw new IllegalArgumentException("Missing origin"); }
		Uri uri = Uri.parse(value);
		if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
			|| uri.getPort() != -1 || !"".equals(uri.getPath())
			|| uri.getQuery() != null || uri.getFragment() != null) {
			throw new IllegalArgumentException("Expected HTTPS origin without path or credentials");
		}
		return value;
	}
}
