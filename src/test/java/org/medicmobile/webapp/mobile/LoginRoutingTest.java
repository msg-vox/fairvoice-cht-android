package org.medicmobile.webapp.mobile;

import android.util.Xml;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.xmlpull.v1.XmlPullParser;
import java.io.FileReader;
import java.io.StringReader;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingTest {
	static LoginRouting configuration() throws Exception {
		XmlPullParser parser = Xml.newPullParser();
		try (FileReader reader = new FileReader("src/fairvoice/res/xml/login_routing.xml")) {
			parser.setInput(reader);
			return LoginRouting.parse(parser);
		}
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

	@Test public void rejectsInvalidConfiguration() throws Exception {
		String manual = "<backend id='manual' origin='https://manual.example' loginPath='/medic/login'/>";
		for (String invalid : new String[] {
			manual + "<route callingCode='44' backend='unknown'/>",
			manual + "<route callingCode='44' backend='manual'/>",
			manual + "<route callingCode='44' backend='manual'/><route callingCode='44' backend='manual'/>",
			manual + manual,
			manual.replace("https:", "http:"),
			manual.replace("https://manual.example", "https://user@manual.example"),
			manual.replace("https://manual.example", "https://manual.example/path")
		}) {
			XmlPullParser parser = Xml.newPullParser();
			parser.setInput(new StringReader("<login-routing manual='manual'>" + invalid + "</login-routing>"));
			assertThrows(IllegalArgumentException.class, () -> LoginRouting.parse(parser));
		}
	}
}
