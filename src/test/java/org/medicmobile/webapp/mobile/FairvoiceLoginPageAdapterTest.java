package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceLoginPageAdapterTest {
	@Test public void detectionRestrictsOriginsAndPaths() throws Exception {
		FairvoiceLoginPageAdapter adapter = new FairvoiceLoginPageAdapter(LoginRoutingTest.configuration().backend("cote"));
		assertEquals(FairvoiceLoginPageAdapter.Page.SMS,
			adapter.pageFor("https://users-cote.fairvoice.net/sms-idp/login/verify"));
		for (String url : new String[] { "http://cote.fairvoice.net/medic/login",
			"https://cote.fairvoice.net:443/medic/login", "https://evil.example/medic/login",
			"https://users-cote.fairvoice.net/login/verify" }) {
			assertEquals(FairvoiceLoginPageAdapter.Page.OTHER, adapter.pageFor(url));
		}
	}

	@Test public void actionsQuoteValuesAndUseConfiguredProvider() throws Exception {
		FairvoiceLoginPageAdapter adapter = new FairvoiceLoginPageAdapter(LoginRoutingTest.configuration().backend("cote"));
		assertTrue(adapter.providerScript(true).contains("Fairvoice SMS Cote"));
		assertTrue(adapter.providerScript(true).contains("matches.length!=1"));
		assertTrue(adapter.fillAndSubmit("login/verify", "otp", "12\"3456").contains("input.value=\"12\\\"3456\""));
		assertTrue(adapter.smsProbe().contains(org.json.JSONObject.quote("/sms-idp/login/verify")));
	}
}
