package org.medicmobile.webapp.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;

import com.google.i18n.phonenumbers.PhoneNumberUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Searchable, permission-free region selector for national phone numbers. */
final class FairvoiceCountryPicker {
	private final Activity activity;
	private AlertDialog dialog;

	FairvoiceCountryPicker(Activity activity) { this.activity = activity; }

	void show(Consumer<String> onSelected) {
		dismiss();
		Locale displayLocale = Locale.getDefault();
		List<Country> countries = new ArrayList<>();
		for (String region : PhoneNumberUtil.getInstance().getSupportedRegions()) {
			countries.add(new Country(region, displayLocale));
		}
		countries.sort(Comparator.comparing(country -> country.name, String.CASE_INSENSITIVE_ORDER));
		ArrayAdapter<Country> adapter = new ArrayAdapter<>(activity,
			android.R.layout.simple_list_item_1, countries);
		LinearLayout content = new LinearLayout(activity);
		content.setOrientation(LinearLayout.VERTICAL);
		int padding = (int) (16 * activity.getResources().getDisplayMetrics().density);
		content.setPadding(padding, padding / 2, padding, 0);
		EditText search = new EditText(activity);
		search.setSingleLine(true);
		search.setInputType(InputType.TYPE_CLASS_TEXT);
		search.setHint(R.string.fairvoice_country_search);
		search.setContentDescription(activity.getString(R.string.fairvoice_country_search));
		content.addView(search);
		ListView list = new ListView(activity);
		list.setAdapter(adapter);
		content.addView(list, new LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, (int) (320 * activity.getResources().getDisplayMetrics().density)));
		search.addTextChangedListener(new TextWatcher() {
			@Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
			@Override public void onTextChanged(CharSequence text, int start, int before, int count) {
				adapter.getFilter().filter(text);
			}
			@Override public void afterTextChanged(Editable text) { }
		});
		list.setOnItemClickListener((parent, view, position, id) -> {
			Country selected = adapter.getItem(position);
			if (selected != null) {
				onSelected.accept(selected.region);
				dismiss();
			}
		});
		dialog = new AlertDialog.Builder(activity)
			.setTitle(R.string.fairvoice_country_title)
			.setView(content)
			.setNegativeButton(android.R.string.cancel, null)
			.create();
		dialog.show();
	}

	void dismiss() {
		if (dialog != null) {
			AlertDialog old = dialog;
			dialog = null;
			old.dismiss();
		}
	}

	static String label(String region, Locale displayLocale) {
		if (region == null) { return null; }
		String name = Locale.forLanguageTag("und-" + region).getDisplayCountry(displayLocale);
		return name + " (+" + FairvoicePhoneNumbers.callingCode(region) + ")";
	}

	private static final class Country {
		final String region;
		final String name;
		final String label;

		Country(String region, Locale displayLocale) {
			this.region = region;
			name = Locale.forLanguageTag("und-" + region).getDisplayCountry(displayLocale);
			label = label(region, displayLocale);
		}

		@Override public String toString() { return label; }
	}
}
