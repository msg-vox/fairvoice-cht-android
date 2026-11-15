package org.medicmobile.webapp.mobile;

import android.app.Fragment;
import android.os.Bundle;
import android.content.Context;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import static org.medicmobile.webapp.mobile.MedicLog.warn;

/** Retains startup work and its snapshot, never the activity or its views. */
public class LoginRoutingReadiness extends Fragment {
	private LoginRoutingRepository.Subscription subscription;
	private SettingsStore ready;
	private boolean started;
	private boolean startupValidated;
	private boolean failed;
	private boolean visible;

	@Override public void onCreate(Bundle state) {
		super.onCreate(state);
		setRetainInstance(true);
	}

	@Override public void onActivityCreated(Bundle state) {
		super.onActivityCreated(state);
		if (!started) {
			started = true;
			Context context = getActivity().getApplicationContext();
			String endpoint = endpoint(context);
			SettingsStore local = SettingsStore.in(context);
			if (endpoint.isEmpty()) { ready = local; }
			if (local instanceof RoutedSettingsStore) {
				RoutedSettingsStore routed = (RoutedSettingsStore) local;
				if (routed.hasSelection() && !routed.isLoginPending()) { ready = routed; }
			}
			if (!endpoint.isEmpty()) { refresh(); }
		}
	}

	@Override public void onStart() {
		super.onStart();
		visible = true;
		render();
	}

	@Override public void onStop() {
		visible = false;
		super.onStop();
	}

	@Override public void onSaveInstanceState(Bundle state) {
		visible = false;
		super.onSaveInstanceState(state);
	}

	String endpoint(Context context) { return context.getString(R.string.login_routing_url); }

	private void refresh() {
		failed = false;
		Context context = getActivity().getApplicationContext();
		String endpoint = endpoint(context);
		subscription = LoginRoutingRepository.in(context).refresh(endpoint, result -> {
			subscription = null;
			if (ready == null) {
				if (result.state == LoginRoutingRepository.State.VALID) {
					try {
						startupValidated = true;
						ready = new RoutedSettingsStore(context.getSharedPreferences(SettingsStore.class.getName(),
							Context.MODE_PRIVATE), result.document.routing, false);
					} catch (IllegalStateException exception) {
						failed = true;
						warn(this, "Failed to prepare routing settings");
					}
				} else { failed = true; }
			}
			render();
		});
	}

	private void render() {
		if (!visible || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) { return; }
		EmbeddedBrowserActivity activity = (EmbeddedBrowserActivity) getActivity();
		if (ready != null) { activity.initializeBrowser(ready, startupValidated); startupValidated = false; return; }
		if (FairvoiceLoginOverlay.showRoutingReadiness(activity, failed, () -> { refresh(); render(); })) { return; }
		LinearLayout layout = new LinearLayout(activity);
		layout.setOrientation(LinearLayout.VERTICAL);
		layout.setGravity(android.view.Gravity.CENTER);
		int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
		layout.setPadding(padding, padding, padding, padding);
		TextView message = new TextView(activity);
		message.setTextAppearance(activity, android.R.style.TextAppearance_Medium);
		message.setGravity(android.view.Gravity.CENTER);
		message.setText(failed ? R.string.login_routing_unavailable : R.string.login_routing_loading);
		layout.addView(message, new LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		if (failed) {
			Button retry = new Button(activity);
			retry.setText(R.string.login_routing_retry);
			retry.setOnClickListener(view -> { refresh(); render(); });
			layout.addView(retry);
		} else { layout.addView(new ProgressBar(activity)); }
		activity.setContentView(layout);
	}

	@Override public void onDestroy() {
		if (subscription != null) { subscription.cancel(); subscription = null; }
		super.onDestroy();
	}
}
