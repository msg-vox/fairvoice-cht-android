package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Local validation of the hash Play services used to address this installed app. */
final class FairvoiceSmsHash {
	private FairvoiceSmsHash() { }

	static Set<String> installed(Context context) throws PackageManager.NameNotFoundException,
		NoSuchAlgorithmException {
		PackageManager manager = context.getPackageManager();
		String packageName = context.getPackageName();
		Signature[] signatures;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			PackageInfo info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
			if (info.signingInfo == null || info.signingInfo.hasMultipleSigners()) {
				return Collections.emptySet();
			}
			// Android verifies this lineage, including the current and previous signers.
			signatures = info.signingInfo.getSigningCertificateHistory();
		} else {
			PackageInfo info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES);
			signatures = info.signatures;
		}
		if (signatures == null || signatures.length == 0) { return Collections.emptySet(); }
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && signatures.length != 1) {
			return Collections.emptySet();
		}
		Set<String> hashes = new LinkedHashSet<>();
		for (Signature signature : signatures) {
			hashes.add(calculate(packageName, signature.toByteArray()));
		}
		return hashes;
	}

	static String calculate(String packageName, byte[] certificate) throws NoSuchAlgorithmException {
		StringBuilder hex = new StringBuilder(certificate.length * 2);
		for (byte value : certificate) {
			hex.append(Character.forDigit((value >> 4) & 0xf, 16));
			hex.append(Character.forDigit(value & 0xf, 16));
		}
		byte[] digest = MessageDigest.getInstance("SHA-256")
			.digest((packageName + " " + hex).getBytes(StandardCharsets.UTF_8));
		return Base64.encodeToString(digest, Base64.NO_WRAP).substring(0, 11);
	}
}
