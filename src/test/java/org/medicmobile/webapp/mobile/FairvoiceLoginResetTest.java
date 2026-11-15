package org.medicmobile.webapp.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Intent;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class FairvoiceLoginResetTest {
	@Test public void relaunchWaitsForCookieRemovalAndFlushEvenWhenNoCookiesExisted() {
		assertRelaunchAfterCleanup(false);
	}

	@Test public void relaunchWaitsForCookieRemovalAndFlushWhenCookiesExisted() {
		assertRelaunchAfterCleanup(true);
	}

	private void assertRelaunchAfterCleanup(boolean removed) {
		Application context = ApplicationProvider.getApplicationContext();
		WebView view = mock(WebView.class);
		WebSettings settings = mock(WebSettings.class);
		when(view.getContext()).thenReturn(context);
		when(view.getSettings()).thenReturn(settings);
		CookieManager cookies = mock(CookieManager.class);
		ArgumentCaptor<ValueCallback<Boolean>> callback = ArgumentCaptor.forClass(ValueCallback.class);
		android.webkit.WebStorage storage = mock(android.webkit.WebStorage.class);
		try (MockedStatic<CookieManager> managers = mockStatic(CookieManager.class);
			MockedStatic<android.webkit.WebStorage> stores = mockStatic(android.webkit.WebStorage.class)) {
			stores.when(android.webkit.WebStorage::getInstance).thenReturn(storage);
			managers.when(CookieManager::getInstance).thenReturn(cookies);
			FairvoiceLoginReset.restart(view);
			verify(view).stopLoading();
			verify(settings).setJavaScriptEnabled(false);
			verify(view).setWebViewClient(any(WebViewClient.class));
			verify(view).setWebChromeClient(null);
			verify(view).loadUrl("about:blank");
			verify(cookies).removeAllCookies(callback.capture());
			verify(cookies, never()).flush();
			assertNull(shadowOf(context).getNextStartedActivity());
			org.mockito.Mockito.doAnswer(invocation -> {
				assertNull(shadowOf(context).getNextStartedActivity());
				return null;
			}).when(cookies).flush();
			callback.getValue().onReceiveValue(removed);
			verify(cookies).flush();
			Intent launch = shadowOf(context).getNextStartedActivity();
			assertEquals(StartupActivity.class.getName(), launch.getComponent().getClassName());
			assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK, launch.getFlags());
			assertNull(launch.getData());
			assertFalse(launch.hasExtra("url"));
			verify(storage, never()).deleteAllData();
			verify(view, never()).clearCache(org.mockito.ArgumentMatchers.anyBoolean());
		}
	}
}
