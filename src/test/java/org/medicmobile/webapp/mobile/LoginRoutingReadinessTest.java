package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingReadinessTest {
	public static class Gate extends LoginRoutingReadiness {
		@Override String endpoint(Context context) { return "https://routing.example/table"; }
	}

	public static class Browser extends EmbeddedBrowserActivity {
		SettingsStore initialized;
		int initializations;
		@Override boolean needsRoutingReadiness() { return true; }
		@Override LoginRoutingReadiness createRoutingReadiness() { return new Gate(); }
		@Override void initializeBrowser(SettingsStore settings, boolean startupValidated) {
			if (initialized == null) { initialized = settings; initializations++; }
		}
	}

	@Test public void firstLoginRetriesAndIgnoresIntentsUntilOnline() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE).edit().clear().commit();
		LoginRoutingRepository repository = mock(LoginRoutingRepository.class);
		org.mockito.ArgumentCaptor<LoginRoutingRepository.Listener> listener =
			org.mockito.ArgumentCaptor.forClass(LoginRoutingRepository.Listener.class);
		when(repository.refresh(anyString(), listener.capture())).thenAnswer(invocation ->
			new LoginRoutingRepository.Subscription(invocation.getArgument(1)));
		try (MockedStatic<LoginRoutingRepository> mocked = mockStatic(LoginRoutingRepository.class)) {
			mocked.when(() -> LoginRoutingRepository.in(any())).thenReturn(repository);
			ActivityController<Browser> controller = Robolectric.buildActivity(Browser.class).setup();
			Browser activity = controller.get();
			activity.getFragmentManager().executePendingTransactions();
			assertNull(activity.initialized);
			android.view.View phone = activity.findViewById(R.id.fairvoicePhoneNumber);
			if (phone != null) {
				assertFalse(phone.isEnabled());
				assertFalse(activity.findViewById(R.id.fairvoiceLoginAutomatic).isEnabled());
				assertTrue(activity.findViewById(R.id.fairvoiceLoginPrivacyPolicy).isShown());
			}
			activity.onNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/tasks")));
			assertNull(activity.initialized);
			listener.getValue().onResult(LoginRoutingRepository.Result.error("transport"));
			android.view.ViewGroup content = activity.findViewById(android.R.id.content);
			Button retry = activity.findViewById(R.id.fairvoiceLoginManual);
			if (retry == null) { retry = (Button) ((LinearLayout) content.getChildAt(0)).getChildAt(1); }
			assertTrue(retry.isShown());
			retry.performClick();
			verify(repository, times(2)).refresh(anyString(), any());
			LoginRouting routing = LoginRoutingTest.configuration();
			listener.getValue().onResult(LoginRoutingRepository.Result.valid(new LoginRoutingFetcher.Document(
				"https://routing.example/table", routing.toJson(), null)));
			assertNotNull(activity.initialized);
			assertEquals(1, activity.initializations);
			controller.pause().stop().destroy();
		}
	}
	@Test public void rotationSharesRequestAndDestroyedActivityCannotNavigate() {
		LoginRoutingRepository repository = mock(LoginRoutingRepository.class);
		org.mockito.ArgumentCaptor<LoginRoutingRepository.Listener> listener =
			org.mockito.ArgumentCaptor.forClass(LoginRoutingRepository.Listener.class);
		LoginRoutingRepository.Subscription subscription = mock(LoginRoutingRepository.Subscription.class);
		when(repository.refresh(anyString(), listener.capture())).thenReturn(subscription);
		try (MockedStatic<LoginRoutingRepository> mocked = mockStatic(LoginRoutingRepository.class)) {
			mocked.when(() -> LoginRoutingRepository.in(any())).thenReturn(repository);
			ActivityController<Browser> controller = Robolectric.buildActivity(Browser.class).setup();
			Browser original = controller.get();
			controller.recreate();
			Browser rotated = controller.get();
			assertNotSame(original, rotated);
			verify(repository).refresh(anyString(), any());
			assertNull(rotated.initialized);
			controller.pause().stop().destroy();
			verify(subscription).cancel();
			listener.getValue().onResult(LoginRoutingRepository.Result.error("transport"));
			assertNull(original.initialized);
			assertNull(rotated.initialized);
		}
	}

	@Test public void completedSessionOpensImmediatelyAndBackgroundFailureDoesNotInterrupt() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		android.content.SharedPreferences prefs = context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		RoutedSettingsStore session = new RoutedSettingsStore(prefs, LoginRoutingTest.configuration());
		session.select(session.routing.backend("cote"), true);
		session.markAuthenticated();
		LoginRoutingRepository repository = mock(LoginRoutingRepository.class);
		org.mockito.ArgumentCaptor<LoginRoutingRepository.Listener> listener =
			org.mockito.ArgumentCaptor.forClass(LoginRoutingRepository.Listener.class);
		when(repository.refresh(anyString(), listener.capture())).thenAnswer(invocation ->
			new LoginRoutingRepository.Subscription(invocation.getArgument(1)));
		try (MockedStatic<LoginRoutingRepository> mocked = mockStatic(LoginRoutingRepository.class);
			MockedStatic<SettingsStore> stores = mockStatic(SettingsStore.class)) {
			mocked.when(() -> LoginRoutingRepository.in(any())).thenReturn(repository);
			stores.when(() -> SettingsStore.in(any())).thenReturn(session);
			ActivityController<Browser> controller = Robolectric.buildActivity(Browser.class).setup();
			Browser activity = controller.get();
			assertSame(session, activity.initialized);
			listener.getValue().onResult(LoginRoutingRepository.Result.error("transport"));
			assertEquals(1, activity.initializations);
			assertEquals("https://cote.fairvoice.net", activity.initialized.getAppUrl());
			controller.pause().stop().destroy();
		}
	}

	@Test public void processRecreationRequiresOnlineEvenWithCachedRouting() throws Exception {
		Context context = ApplicationProvider.getApplicationContext();
		context.getSharedPreferences(SettingsStore.class.getName(), Context.MODE_PRIVATE).edit().clear().commit();
		LoginRoutingRepository repository = mock(LoginRoutingRepository.class);
		LoginRoutingFetcher.Document document = new LoginRoutingFetcher.Document("https://routing.example/table",
			LoginRoutingTest.configuration().toJson(), null);
		when(repository.readLocal(anyString())).thenReturn(LoginRoutingRepository.Result.valid(document));
		org.mockito.ArgumentCaptor<LoginRoutingRepository.Listener> listener =
			org.mockito.ArgumentCaptor.forClass(LoginRoutingRepository.Listener.class);
		when(repository.refresh(anyString(), listener.capture())).thenAnswer(invocation ->
			new LoginRoutingRepository.Subscription(invocation.getArgument(1)));
		try (MockedStatic<LoginRoutingRepository> mocked = mockStatic(LoginRoutingRepository.class)) {
			mocked.when(() -> LoginRoutingRepository.in(any())).thenReturn(repository);
			ActivityController<Browser> first = Robolectric.buildActivity(Browser.class).setup();
			android.os.Bundle state = new android.os.Bundle();
			first.saveInstanceState(state).pause().stop().destroy();
			ActivityController<Browser> restored = Robolectric.buildActivity(Browser.class).create(state).start().resume();
			assertNull(restored.get().initialized);
			verify(repository, times(2)).refresh(anyString(), any());
			verify(repository, never()).readLocal(anyString());
			restored.pause().stop();
			listener.getValue().onResult(LoginRoutingRepository.Result.valid(document));
			assertNull(restored.get().initialized);
			restored.restart().start().resume();
			assertNotNull(restored.get().initialized);
			restored.pause().stop().destroy();
		}
	}

}
