package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.pm.PackageManager;
import android.telephony.TelephonyManager;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;

import java.util.Locale;

/** Country suggestions and number formatting for the Fairvoice SMS form. */
final class FairvoicePhoneNumbers {
	private static final PhoneNumberUtil NUMBERS = PhoneNumberUtil.getInstance();

	private FairvoicePhoneNumbers() { }

	static String suggestedRegion(Context context) {
		String sim = null;
		if (context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY_SUBSCRIPTION)) {
			TelephonyManager telephony = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
			if (telephony != null) {
				try { sim = telephony.getSimCountryIso(); }
				catch (SecurityException | UnsupportedOperationException ignored) { /* use fallback */ }
			}
		}
		return suggestedRegion(sim, networkRegion(context), Locale.getDefault().getCountry());
	}

	/** Current network country only; SIM and device locale may describe a different country. */
	static String networkRegion(Context context) {
		if (context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS)) {
			TelephonyManager telephony = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
			if (telephony != null) {
				try { return supportedRegion(telephony.getNetworkCountryIso()); }
				catch (SecurityException | UnsupportedOperationException ignored) { /* country unavailable */ }
			}
		}
		return null;
	}

	static String suggestedRegion(String sim, String network, String device) {
		for (String candidate : new String[] { sim, network, device }) {
			String region = supportedRegion(candidate);
			if (region != null) { return region; }
		}
		return null;
	}

	static String supportedRegion(String region) {
		if (region == null) { return null; }
		String upper = region.trim().toUpperCase(Locale.ROOT);
		return NUMBERS.getSupportedRegions().contains(upper) ? upper : null;
	}

	static String regionOfInternationalNumber(String raw) {
		if (raw == null || !raw.trim().startsWith("+")) { return null; }
		try {
			PhoneNumber parsed = NUMBERS.parse(raw, "ZZ");
			return supportedRegion(NUMBERS.getRegionCodeForNumber(parsed));
		} catch (NumberParseException ignored) {
			return null;
		}
	}

	static String normalize(String raw, String region) {
		if (raw == null) { return null; }
		String value = raw.trim();
		if (value.isEmpty() || !value.matches("\\+?[\\p{Nd} ()-]+")) { return null; }
		String defaultRegion = supportedRegion(region);
		if (!value.startsWith("+") && defaultRegion == null) { return null; }
		try {
			PhoneNumber parsed = NUMBERS.parse(value,
				defaultRegion == null ? "ZZ" : defaultRegion);
			return NUMBERS.isValidNumber(parsed)
				? NUMBERS.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164) : null;
		} catch (NumberParseException ignored) {
			return null;
		}
	}

	static int callingCode(String region) {
		String supported = supportedRegion(region);
		return supported == null ? 0 : NUMBERS.getCountryCodeForRegion(supported);
	}
}
