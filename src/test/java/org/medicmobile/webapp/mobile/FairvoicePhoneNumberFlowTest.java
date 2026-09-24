package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class FairvoicePhoneNumberFlowTest {
	@Test public void normalizesInternationalNumbersWithoutGuessingCountry() {
		assertEquals("+447700900000", FairvoicePhoneNumberFlow.normalize(" +44 (7700) 900-000 "));
		assertEquals("+447700900000", FairvoicePhoneNumberFlow.normalize("0044 7700 900000"));
		assertEquals("+254712345678", FairvoicePhoneNumberFlow.normalize("+254712345678"));
	}

	@Test public void rejectsNumbersThatCannotBeSafelySubmitted() {
		assertNull(FairvoicePhoneNumberFlow.normalize(null));
		assertNull(FairvoicePhoneNumberFlow.normalize(""));
		assertNull(FairvoicePhoneNumberFlow.normalize("07700900000"));
		assertNull(FairvoicePhoneNumberFlow.normalize("+44"));
		assertNull(FairvoicePhoneNumberFlow.normalize("+0123456789"));
		assertNull(FairvoicePhoneNumberFlow.normalize("+4412345678901234"));
		assertNull(FairvoicePhoneNumberFlow.normalize("+44;alert(1)"));
	}
}
