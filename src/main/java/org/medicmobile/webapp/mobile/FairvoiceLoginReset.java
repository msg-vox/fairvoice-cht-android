package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.Intent;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Discards browser authentication without deleting CHT's offline databases. */
final class FairvoiceLoginReset {
	private FairvoiceLoginReset() { }

	static void restart(WebView view) {
		Context context = view.getContext().getApplicationContext();
		// Prevent the old login document from running scripts or driving navigation during cleanup.
		view.stopLoading();
		view.getSettings().setJavaScriptEnabled(false);
		view.setWebViewClient(new WebViewClient());
		view.setWebChromeClient(null);
		view.loadUrl("about:blank");
		CookieManager cookies = CookieManager.getInstance();
		// Include CHT, Rauthy and SMS provider cookies, including persistent sessions.
		cookies.removeAllCookies(removed -> {
			cookies.flush();
			Intent intent = new Intent(context, StartupActivity.class);
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
			context.startActivity(intent);
		});
	}
}
