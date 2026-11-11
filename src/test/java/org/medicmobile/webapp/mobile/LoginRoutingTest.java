package org.medicmobile.webapp.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingTest {
	static LoginRouting configuration() throws Exception {
		return LoginRouting.parseJson(jsonFixture().toString());
	}

	static RoutedSettingsStore settings() throws Exception {
		android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
		android.content.SharedPreferences prefs = context.getSharedPreferences("coordinator-test", 0);
		prefs.edit().clear().commit();
		return new RoutedSettingsStore(prefs, configuration());
	}

	@Test public void resolvesFinalNumbersAndExplicitCountryOverrides() throws Exception {
		LoginRouting routing = configuration();
		assertEquals("cote", routing.resolve("+2250701234567").id);
		assertEquals("hredd", routing.resolve("+919876543210").id);
		assertEquals("staging", routing.resolve("+447911123456").id);
		assertEquals("staging", routing.resolve("+33612345678").id);
		assertEquals("hredd", routing.resolve(FairvoicePhoneNumbers.normalize("9876543210", "IN")).id);
		assertEquals("hredd", routing.resolve(FairvoicePhoneNumbers.normalize("+919876543210", "FR")).id);
		assertNull(routing.resolve("+12025550123"));
		assertNull(routing.resolve("+91"));
		assertNull(routing.manual.provider);
	}

	@Test public void fairvoiceUsesConfiguredDynamicRoutingUrl() {
		android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
		assertEquals("https://sms-idp.fairvoice.net/android/configuration.json",
			context.getString(R.string.login_routing_url));
	}

	private static JSONObject jsonFixture() throws Exception {
		return new JSONObject(new String(Files.readAllBytes(Paths.get("src/test/resources/fairvoice-login-routing-v1.json")), StandardCharsets.UTF_8));
	}

	private static void assertInvalidJson(JSONObject document) {
		assertThrows(document.toString(), IllegalArgumentException.class,
			() -> LoginRouting.parseJson(document.toString()));
	}

	@Test public void jsonRoundTripPreservesSnapshots() throws Exception {
		LoginRouting original = configuration();
		LoginRouting json = LoginRouting.parseJson(original.toJson());
		assertEquals(original.manual.id, json.manual.id);
		for (String id : new String[] { "manual", "cote", "hredd", "staging" }) {
			LoginRouting.Backend expected = original.backend(id);
			LoginRouting.Backend actual = json.backend(id);
			assertEquals(expected.id, actual.id);
			assertEquals(expected.origin, actual.origin);
			assertEquals(expected.loginUrl(), actual.loginUrl());
			assertEquals(expected.provider, actual.provider);
			assertEquals(expected.authOrigin, actual.authOrigin);
			assertEquals(expected.smsOrigin, actual.smsOrigin);
		}
		for (String number : new String[] { "+2250701234567", "+919876543210", "+447911123456", "+33612345678",
			FairvoicePhoneNumbers.normalize("9876543210", "IN"),
			FairvoicePhoneNumbers.normalize("+919876543210", "FR") }) {
			assertEquals(original.resolve(number).id, json.resolve(number).id);
		}
		for (String number : new String[] { null, "", "+12025550123", "+91", "9876543210", "00447911123456",
			"+44 7911 123456" }) {
			assertNull(original.resolve(number));
			assertNull(json.resolve(number));
		}
		assertNull(json.backend("unknown"));
		assertTrue(LoginRouting.hasOrigin(json.manual.loginUrl(), json.manual.origin));
		assertFalse(LoginRouting.hasOrigin("https://user@playstore.fairvoice.net/", json.manual.origin));
		assertFalse(LoginRouting.hasOrigin("https://playstore.fairvoice.net.evil.example/", json.manual.origin));
	}

	@Test public void jsonRequiresEveryTopLevelFieldAndValidManualBackend() throws Exception {
		for (String field : new String[] { "schemaVersion", "manual", "backends", "routes" }) {
			JSONObject document = jsonFixture();
			document.remove(field);
			assertInvalidJson(document);
		}
		for (String id : new String[] { "", "unknown", "cote" }) {
			assertInvalidJson(jsonFixture().put("manual", id));
		}
		JSONObject document = jsonFixture();
		document.getJSONArray("backends").getJSONObject(3).put("provider", "Manual provider");
		assertInvalidJson(document);
		assertInvalidJson(jsonFixture().put("backends", new JSONArray()));
		assertThrows(IllegalArgumentException.class, () -> LoginRouting.parseJson("{}"));
	}

	@Test public void jsonRejectsDuplicateIdsCodesAndUnknownReferences() throws Exception {
		JSONObject document = jsonFixture();
		JSONArray backends = document.getJSONArray("backends");
		backends.put(backends.getJSONObject(0));
		assertInvalidJson(document);
		document = jsonFixture();
		JSONArray routes = document.getJSONArray("routes");
		routes.put(routes.getJSONObject(0));
		assertInvalidJson(document);
		for (String id : new String[] { "unknown", "manual", "" }) {
			document = jsonFixture();
			document.getJSONArray("routes").getJSONObject(0).put("backend", id);
			assertInvalidJson(document);
		}
	}

	@Test public void jsonRejectsInvalidCallingCodesAndMissingRouteFields() throws Exception {
		for (String code : new String[] { "", "0", "01", "1234", "+44", " 44", "GB", "4.4" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("routes").getJSONObject(0).put("callingCode", code);
			assertInvalidJson(document);
		}
		for (String field : new String[] { "callingCode", "backend" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("routes").getJSONObject(0).remove(field);
			assertInvalidJson(document);
		}
	}

	@Test public void jsonRejectsWrongTopLevelTypesAndUnsupportedVersions() throws Exception {
		for (Object value : new Object[] { JSONObject.NULL, true, "1", 0, 2, -1, 1.5, new JSONObject(), new JSONArray() }) {
			assertInvalidJson(jsonFixture().put("schemaVersion", value));
		}
		for (Object value : new Object[] { JSONObject.NULL, true, 1, new JSONObject(), new JSONArray() }) {
			assertInvalidJson(jsonFixture().put("manual", value));
		}
		for (String field : new String[] { "backends", "routes" }) {
			for (Object value : new Object[] { JSONObject.NULL, true, 1, "[]", new JSONObject() }) {
				assertInvalidJson(jsonFixture().put(field, value));
			}
			for (Object value : new Object[] { JSONObject.NULL, true, 1, "backend", new JSONArray() }) {
				assertInvalidJson(jsonFixture().put(field, new JSONArray().put(value)));
			}
		}
	}

	@Test public void jsonNeverCoercesStringFieldsOrAcceptsExplicitNulls() throws Exception {
		for (String field : new String[] { "id", "origin", "loginPath", "provider", "authOrigin", "smsOrigin",
			"callingCode", "backend" }) {
			for (Object value : new Object[] { JSONObject.NULL, true, 225, new JSONObject(), new JSONArray() }) {
				JSONObject document = jsonFixture();
				String array = field.equals("callingCode") || field.equals("backend") ? "routes" : "backends";
				document.getJSONArray(array).getJSONObject(0).put(field, value);
				assertInvalidJson(document);
			}
		}
	}

	@Test public void jsonRejectsMissingBackendValuesAndIncompleteAutomaticBackends() throws Exception {
		for (String field : new String[] { "id", "origin", "loginPath", "provider", "authOrigin", "smsOrigin" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("backends").getJSONObject(0).remove(field);
			assertInvalidJson(document);
			document = jsonFixture();
			document.getJSONArray("backends").getJSONObject(0).put(field, "");
			assertInvalidJson(document);
		}
		JSONObject document = jsonFixture();
		document.getJSONArray("backends").getJSONObject(0).put("provider", " \t ");
		assertInvalidJson(document);
	}

	@Test public void jsonPreservesOriginAndLoginPathRestrictions() throws Exception {
		for (String field : new String[] { "origin", "authOrigin" }) {
			for (String origin : new String[] { "http://example.org", "https://user:pass@example.org",
				"https://example.org/", "https://example.org/path", "https://example.org?query=1",
				"https://example.org#fragment", "https://example.org:443", "/relative", "" }) {
				JSONObject document = jsonFixture();
				document.getJSONArray("backends").getJSONObject(0).put(field, origin);
				assertInvalidJson(document);
			}
		}
		for (String path : new String[] { "", "medic/login", "//example.org/login", "https://example.org/login",
			"/medic/login?query=1", "/medic/login#fragment" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("backends").getJSONObject(0).put("loginPath", path);
			assertInvalidJson(document);
		}
	}

	@Test public void smsBasePreservesConfiguredPathAndRoundTrips() throws Exception {
		for (String base : new String[] { "https://example.org/", "https://example.org/custom/sms/",
			"https://example.org/custom/sms" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("backends").getJSONObject(0).put("smsOrigin", base);
			LoginRouting routing = LoginRouting.parseJson(document.toString());
			String normalized = base.endsWith("/") ? base : base + "/";
			assertEquals(normalized, routing.backend("cote").smsOrigin);
			assertEquals(android.net.Uri.parse(normalized).getPath() + "authorize",
				routing.backend("cote").smsPath("authorize"));
			assertEquals(normalized, LoginRouting.parseJson(routing.toJson()).backend("cote").smsOrigin);
		}
		for (String base : new String[] { "http://example.org/sms/", "https://user@example.org/sms/",
			"https://example.org:443/sms/", "https://example.org/sms/?a=b", "https://example.org/sms/#x" }) {
			JSONObject document = jsonFixture();
			document.getJSONArray("backends").getJSONObject(0).put("smsOrigin", base);
			assertInvalidJson(document);
		}
	}

	@Test public void jsonAcceptsUnknownAdditiveFieldsAtEveryLevel() throws Exception {
		JSONObject document = jsonFixture();
		document.put("metadata", new JSONObject().put("revision", new JSONArray().put(2).put(JSONObject.NULL)));
		document.getJSONArray("backends").getJSONObject(0).put("futureFlag", true);
		document.getJSONArray("routes").getJSONObject(0).put("futureRoute", new JSONObject().put("value", 42));
		LoginRouting routing = LoginRouting.parseJson(document.toString());
		assertEquals("cote", routing.resolve("+2250701234567").id);
		assertEquals("staging", routing.resolve("+447911123456").id);
	}

	@Test public void jsonAllowsManualOnlyTablesAndFieldsInAnyOrder() throws Exception {
		String document = "{\"routes\":[],\"backends\":[{\"loginPath\":\"/medic/login\"," +
			"\"origin\":\"https://manual.example\",\"id\":\"manual\"}],\"manual\":\"manual\",\"schemaVersion\":1}";
		LoginRouting routing = LoginRouting.parseJson(document);
		assertEquals("https://manual.example/medic/login", routing.manual.loginUrl());
		assertNull(routing.resolve("+447911123456"));
		assertNull(routing.manual.provider);
	}

	@Test public void jsonRejectsMalformedTruncatedTrailingAndAmbiguousDocuments() throws Exception {
		String valid = jsonFixture().toString();
		for (String document : new String[] { null, "", "[]", "null", "true", "{", valid.substring(0, valid.length() - 1),
			valid + "{}", valid + " garbage", valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":2"),
			valid.replace("\"manual\":\"manual\"", "\"manual\":\"manual\",\"manual\":\"cote\""),
			valid.replace("\"id\":\"cote\"", "\"id\":\"cote\",\"id\":\"changed\""),
			"/*comment*/" + valid, valid.replace("\"schemaVersion\"", "schemaVersion") }) {
			assertThrows(IllegalArgumentException.class, () -> LoginRouting.parseJson(document));
		}
		assertNotNull(LoginRouting.parseJson(" \n" + valid + " \n"));
	}

}
