package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class FairvoicePhoneNumbersTest {
	@Test public void suggestsSimBeforeNetworkAndDeviceRegion() {
		assertEquals("GB", FairvoicePhoneNumbers.suggestedRegion("gb", "FR", "US"));
		assertEquals("FR", FairvoicePhoneNumbers.suggestedRegion("", "fr", "US"));
		assertEquals("US", FairvoicePhoneNumbers.suggestedRegion(null, "XX", "us"));
		assertNull(FairvoicePhoneNumbers.suggestedRegion(null, "", "XX"));
	}

	@Test public void acceptsNationalNumbersUsingSelectedCountry() {
		assertEquals("+447400123456", FairvoicePhoneNumbers.normalize("07400 123456", "GB"));
		assertNull(FairvoicePhoneNumbers.normalize("07400 123456", "US"));
		assertEquals("+33612345678", FairvoicePhoneNumbers.normalize("06 12 34 56 78", "FR"));
		assertEquals("+390212345678", FairvoicePhoneNumbers.normalize("02 1234 5678", "IT"));
		assertEquals("+447400123456", FairvoicePhoneNumbers.normalize("07400 123456", "gb"));
	}

	@Test public void internationalNumberWorksWithoutSuggestedCountry() {
		assertEquals("+447400123456", FairvoicePhoneNumbers.normalize("+44 (7400) 123-456", null));
		assertEquals("+254712345678", FairvoicePhoneNumbers.normalize("+254712345678", "GB"));
		assertEquals("GB", FairvoicePhoneNumbers.regionOfInternationalNumber("+447400123456"));
	}

	@Test public void internationalDialingPrefixDependsOnCountry() {
		assertEquals("+447400123456", FairvoicePhoneNumbers.normalize("0044 7400 123456", "GB"));
		assertNull(FairvoicePhoneNumbers.normalize("0044 7400 123456", "US"));
	}

	@Test public void rejectsUnsafeOrUnusableInput() {
		assertNull(FairvoicePhoneNumbers.normalize(null, "GB"));
		assertNull(FairvoicePhoneNumbers.normalize("", "GB"));
		assertNull(FairvoicePhoneNumbers.normalize("07400 123456", null));
		assertNull(FairvoicePhoneNumbers.normalize("+44", null));
		assertNull(FairvoicePhoneNumbers.normalize("+44;alert(1)", "GB"));
		assertNull(FairvoicePhoneNumbers.normalize("+4412345678901234", "GB"));
	}
}
