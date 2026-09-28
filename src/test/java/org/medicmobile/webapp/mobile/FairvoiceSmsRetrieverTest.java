package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceSmsRetrieverTest {
	private static final String HASH = "AbCdEfGh+12";

	@Test public void acceptsOnlyExactFairvoiceTemplateForInstalledHash() {
		assertEquals("123456", FairvoiceSmsRetriever.parse(
			"Fairvoice login code: 123456\n" + HASH, HASH));
		assertNull(FairvoiceSmsRetriever.parse("123456\n" + HASH, HASH));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 12345\n" + HASH, HASH));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\nWrongHash12", HASH));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\n" + HASH + " extra", HASH));
		assertNull(FairvoiceSmsRetriever.parse(null, HASH));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\n" + HASH, null));
	}
}
