package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonToken;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.StringReader;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Immutable login destinations. Only an empty legacy XML resource disables routing. */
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
			this.smsOrigin = smsOrigin == null ? null : checkedSmsBase(smsOrigin);
		}

		String smsPath(String route) { return Uri.parse(smsOrigin).getPath() + route; }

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

	String toJson() {
		try {
			org.json.JSONArray entries = new org.json.JSONArray();
			for (Backend backend : backends.values()) {
				entries.put(new org.json.JSONObject().put("id", backend.id).put("origin", backend.origin)
					.put("loginPath", backend.loginPath).put("provider", backend.provider)
					.put("authOrigin", backend.authOrigin).put("smsOrigin", backend.smsOrigin));
			}
			org.json.JSONArray codes = new org.json.JSONArray();
			for (Map.Entry<String, String> route : routes.entrySet()) {
				codes.put(new org.json.JSONObject().put("callingCode", route.getKey()).put("backend", route.getValue()));
			}
			return new org.json.JSONObject().put("schemaVersion", 1).put("manual", manual.id)
				.put("backends", entries).put("routes", codes).toString();
		} catch (org.json.JSONException exception) { throw new IllegalStateException(exception); }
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
					addBackend(backends, backend);
					break;
				case "route":
					addRoute(routes, parser.getAttributeValue(null, "callingCode"),
						parser.getAttributeValue(null, "backend"));
					break;
				default:
					throw new IllegalArgumentException("Unknown login routing element");
			}
		}
		if (manualId == null && backends.isEmpty() && routes.isEmpty()) { return null; }
		return new LoginRouting(backends, routes, manualId);
	}

	/** Parses one complete version 1 document, or throws without publishing a partial model. */
	static LoginRouting parseJson(String document) {
		if (document == null) { throw new IllegalArgumentException("Missing login routing JSON"); }
		try (JsonReader reader = new JsonReader(new StringReader(document))) {
			Map<String, Backend> backends = new LinkedHashMap<>();
			Map<String, String> routes = new LinkedHashMap<>();
			Set<String> fields = new HashSet<>();
			String manualId = null;
			reader.beginObject();
			while (reader.hasNext()) {
				String field = reader.nextName();
				if (!fields.add(field)) { throw new IllegalArgumentException("Duplicate routing field"); }
				switch (field) {
					case "schemaVersion":
						if (reader.peek() != JsonToken.NUMBER || !"1".equals(reader.nextString())) {
							throw new IllegalArgumentException("Unsupported routing schema version");
						}
						break;
					case "manual":
						manualId = readString(reader);
						break;
					case "backends":
						backends = readBackends(reader);
						break;
					case "routes":
						routes = readRoutes(reader);
						break;
					default:
						reader.skipValue();
				}
			}
			reader.endObject();
			if (!fields.containsAll(Arrays.asList("schemaVersion", "manual", "backends", "routes"))
				|| reader.peek() != JsonToken.END_DOCUMENT) {
				throw new IllegalArgumentException("Incomplete login routing JSON");
			}
			return new LoginRouting(backends, routes, manualId);
		} catch (IOException | IllegalStateException exception) {
			throw new IllegalArgumentException("Invalid login routing JSON", exception);
		}
	}

	private static Map<String, Backend> readBackends(JsonReader reader) throws IOException {
		Map<String, Backend> backends = new LinkedHashMap<>();
		reader.beginArray();
		while (reader.hasNext()) {
			Map<String, String> values = readFields(reader,
				"id", "origin", "loginPath", "provider", "authOrigin", "smsOrigin");
			addBackend(backends, new Backend(values.get("id"), values.get("origin"),
				values.get("loginPath"), values.get("provider"),
				values.get("authOrigin"), values.get("smsOrigin")));
		}
		reader.endArray();
		return backends;
	}

	private static Map<String, String> readRoutes(JsonReader reader) throws IOException {
		Map<String, String> routes = new LinkedHashMap<>();
		reader.beginArray();
		while (reader.hasNext()) {
			Map<String, String> values = readFields(reader, "callingCode", "backend");
			addRoute(routes, values.get("callingCode"), values.get("backend"));
		}
		reader.endArray();
		return routes;
	}

	private static Map<String, String> readFields(JsonReader reader, String... names) throws IOException {
		Map<String, String> values = new LinkedHashMap<>();
		Set<String> fields = new HashSet<>();
		reader.beginObject();
		while (reader.hasNext()) {
			String field = reader.nextName();
			if (!fields.add(field)) { throw new IllegalArgumentException("Duplicate routing field"); }
			if (Arrays.asList(names).contains(field)) { values.put(field, readString(reader)); }
			else { reader.skipValue(); }
		}
		reader.endObject();
		return values;
	}

	private static String readString(JsonReader reader) throws IOException {
		if (reader.peek() != JsonToken.STRING) { throw new IllegalArgumentException("Expected routing string"); }
		return reader.nextString();
	}

	private static void addBackend(Map<String, Backend> backends, Backend backend) {
		if (backends.put(backend.id, backend) != null) { throw new IllegalArgumentException("Duplicate backend"); }
	}

	private static void addRoute(Map<String, String> routes, String code, String backendId) {
		if (code == null || !code.matches("[1-9][0-9]{0,2}") || routes.containsKey(code)) {
			throw new IllegalArgumentException("Invalid or duplicate calling code");
		}
		routes.put(code, backendId);
	}

	static boolean hasOrigin(String url, String origin) {
		if (url == null || origin == null) { return false; }
		Uri uri = Uri.parse(url);
		Uri expected = Uri.parse(origin);
		return "https".equals(uri.getScheme()) && uri.getUserInfo() == null
			&& expected.getHost().equals(uri.getHost()) && expected.getPort() == uri.getPort();
	}

	/** smsOrigin is a base URL, including the deployment's path prefix. */
	private static String checkedSmsBase(String value) {
		Uri uri = Uri.parse(value);
		checkedOrigin(uri.buildUpon().path("").build().toString());
		String path = uri.getEncodedPath();
		return value + (path.endsWith("/") ? "" : "/");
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
