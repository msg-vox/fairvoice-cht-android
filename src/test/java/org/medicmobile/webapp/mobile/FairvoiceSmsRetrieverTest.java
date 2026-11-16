package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceSmsRetrieverTest {
	private static final String HASH = "AbCdEfGh+12";
	private static final Set<String> HASHES = Collections.singleton(HASH);

	@Test public void acceptsOnlyExactFairvoiceTemplateForInstalledHash() {
		assertEquals("123456", FairvoiceSmsRetriever.parse(
			"Fairvoice login code: 123456\n" + HASH, HASHES));
		assertNull(FairvoiceSmsRetriever.parse("123456\n" + HASH, HASHES));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 12345\n" + HASH, HASHES));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\nWrongHash12", HASHES));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\n" + HASH + " extra", HASHES));
		assertNull(FairvoiceSmsRetriever.parse(null, HASHES));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 123456\n" + HASH, null));
	}
	@Test public void acceptsEveryVerifiedSigningHistoryHash() {
		Set<String> history = new LinkedHashSet<>(Arrays.asList(
			"tHDbbS/HiAb", "htLbatmAPTO", "rvqoJXN39Oe"));
		for (String hash : history) {
			assertEquals("195473", FairvoiceSmsRetriever.parse(
				"Fairvoice login code: 195473\r\n" + hash, history));
		}
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 195473\n" + HASH, history));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 195473\n" + HASH,
			Collections.emptySet()));
		assertNull(FairvoiceSmsRetriever.parse("", history));
		assertNull(FairvoiceSmsRetriever.parse("Fairvoice login code: 195473\n" + "tHDbbS/HiAb\n", history));
	}

	@Test @Config(sdk = 28)
	public void installedHashesIncludeEveryCertificateInVerifiedHistory() throws Exception {
		Context context = mock(Context.class);
		PackageManager manager = mock(PackageManager.class);
		SigningInfo signing = mock(SigningInfo.class);
		String packageName = "com.msgvox.mobile.fairvoice";
		Signature[] history = { new Signature("0102"), new Signature("0304"), new Signature("0506") };
		PackageInfo info = new PackageInfo();
		info.signingInfo = signing;
		when(context.getPackageName()).thenReturn(packageName);
		when(context.getPackageManager()).thenReturn(manager);
		when(manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)).thenReturn(info);
		when(signing.getSigningCertificateHistory()).thenReturn(history);
		Set<String> hashes = FairvoiceSmsHash.installed(context);
		assertEquals(3, hashes.size());
		for (Signature certificate : history) {
			String hash = FairvoiceSmsHash.calculate(packageName, certificate.toByteArray());
			assertEquals("195473", FairvoiceSmsRetriever.parse(
				"Fairvoice login code: 195473\n" + hash, hashes));
		}
	}

}
