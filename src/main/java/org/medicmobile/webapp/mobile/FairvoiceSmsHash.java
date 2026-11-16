package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.log;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Local validation of the hash Play services used to address this installed app. */
final class FairvoiceSmsHash {
	private FairvoiceSmsHash() { }

	static String installed(Context context) throws PackageManager.NameNotFoundException,
		NoSuchAlgorithmException {
		PackageManager manager = context.getPackageManager();
		String packageName = context.getPackageName();
		Signature[] signatures;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			PackageInfo info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
			signatures = info.signingInfo.getApkContentsSigners();
			// Diagnostic only: keep validation based on the current signer.
			Signature[] history = info.signingInfo.getSigningCertificateHistory();
			log(FairvoiceSmsHash.class,
				"SMS signing diagnostic: package=%s, multipleSigners=%s, historyCount=%d",
				packageName, info.signingInfo.hasMultipleSigners(), history == null ? 0 : history.length);
			if (history != null) {
				for (int index = 0; index < history.length; index++) {
					byte[] certificate = history[index].toByteArray();
					byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate);
					StringBuilder hex = new StringBuilder(fingerprint.length * 2);
					for (byte value : fingerprint) {
						hex.append(Character.forDigit((value >> 4) & 0xf, 16));
						hex.append(Character.forDigit(value & 0xf, 16));
					}
					log(FairvoiceSmsHash.class,
						"SMS signing diagnostic: historyIndex=%d, certSha256=%s, smsHash=%s",
						index, hex.toString(), calculate(packageName, certificate));
				}
			}
		} else {
			PackageInfo info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES);
			signatures = info.signatures;
		}
		if (signatures == null || signatures.length != 1) { return null; }
		return calculate(packageName, signatures[0].toByteArray());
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
