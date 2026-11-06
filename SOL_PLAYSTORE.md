# Google Play submission code review

Reviewed: 2026-11-06. Source revision: `b889acad`.

## Scope and conclusion

This is a static review of the current Fairvoice Android app, its manifest/resources, authentication and WebView code, build configuration, and checked-in privacy policy against current Google Play guidance. Despite the historical multi-brand description in AGENTS.md, this checkout declares only the `fairvoice` flavor (`com.msgvox.mobile.fairvoice`).

Two concrete functionality defects should be fixed before submission. Reviewer access and accurate data declarations are also important submission gates. Conditional concerns below are not assertions that Google will reject the app.

No APK/AAB was built or exercised on a device. Play Console declarations, reviewer credentials, deployed surveys, authentication services, and server retention/deletion behavior were unavailable. A browser-tool attempt to retrieve the configured public privacy-policy URL failed; this does not establish that the URL is broken. No production accounts or survey data were accessed.

## Findings supported by code

### 1. High — registered app-link activity has no implementation

**Evidence:** `src/fairvoice/AndroidManifest.xml:8` registers exported `AppUrlIntentActivity` for the Côte d’Ivoire, HREDD, and Play Store deployment hosts. No corresponding Java class exists in this checkout. The Gradle dependencies are ordinary libraries and do not supply this application-specific class. The main manifest separately registers `EmbeddedBrowserActivity` for the configured app host.

**Failure:** When Android resolves a link to the missing activity, launching it will fail to instantiate the class. This can break app links encountered during review or normal use. The duplicate host registration also makes it unsafe to assume links always reach the implemented activity.

**Action:** Remove the stale activity registration or implement and test the intended routing activity. Ensure incoming links pass through the existing strict backend/origin checks. Verify the merged release manifest and launch each advertised host on a device, both with the app closed and already running.

**Policy relevance:** Crashes and abnormal operation can cause rejection under [Functionality, Content, and User Experience](https://support.google.com/googleplay/android-developer/answer/9898783?hl=en).

### 2. High if surveys use attachments — file selection is blocked on Android 12 and earlier

**Evidence:** `src/fairvoice/AndroidManifest.xml:5` removes `READ_EXTERNAL_STORAGE`. However, `FilePickerHandler.java:84` requires that permission before opening its `ACTION_GET_CONTENT` chooser. `RequestStoragePermissionActivity.java:71` bypasses the request only on Android 13 and later; earlier versions show a permission request and can redirect the user to app settings after denial.

**Failure:** On a supported older Android device, selecting a survey file/photo requests a permission absent from the installed manifest. Users cannot grant it, and the file picker cannot proceed. A required attachment could prevent survey completion. Android 13+ avoids this specific failure through the activity’s version guard.

**Action:** Open the system document chooser without broad storage permission; it grants access to the selected URI. Keep Fairvoice’s permission removal. Test image, document, and capture flows on Android 12 and a current release, including cancellation. If deployed surveys never offer attachments, this is a dormant defect rather than an established review blocker.

**Policy relevance:** Broken advertised or required functionality falls under [Functionality, Content, and User Experience](https://support.google.com/googleplay/android-developer/answer/9898783?hl=en).

### 3. Medium — external links can crash the WebView activity when no handler exists

**Evidence:** `UrlHandler.java:96–100` sends unrelated URLs directly to `startActivity(new Intent(ACTION_VIEW, uri))` without handling `ActivityNotFoundException`. The same file’s `launchCustomTab` assumes a browser is available. The privacy-policy button in `FairvoiceLoginOverlay.java:42–45` also starts an external browser without a fallback.

**Failure:** A survey/help link using an unsupported scheme, or a device without an appropriate handler, can terminate the activity. A device without telephony handlers is a useful case for `tel:`/`sms:` links, which the code explicitly intends to support.

**Action:** Catch missing-handler failures and give an actionable message; allow only intended external schemes. Test unsupported schemes and absent browser/telephony handlers. This is conditional on the link content and device, not a claim that ordinary HTTPS links always crash.

**Policy relevance:** [Broken Functionality](https://support.google.com/googleplay/android-developer/answer/9898783?hl=en).

## Submission risks requiring hosted-app or Play Console verification

### 4. High — reviewers need reusable access beyond SMS login

**Evidence:** `src/fairvoice/res/xml/login_routing.xml` routes phone prefixes to distinct backends; UK and French numbers use the backend named `staging`. A separate manual-login backend points to `https://playstore.fairvoice.net`. `FairvoiceLoginOverlay` exposes Manual login, so a potential review path already exists.

**Risk:** An OTP tied to a staff phone, an empty demo deployment, or credentials that only expose one restricted part of the app can prevent meaningful review. The code cannot establish that the manual backend has working credentials or representative surveys. Routing real users to a staging-named backend also warrants checking that it is maintained and appropriate for production.

**Action:** Supply durable manual-login credentials and precise navigation instructions in Play Console App access. Make representative functionality available with synthetic data, without staff assistance or access to real farmers’ records. Check all user-facing deployments, not only the review backend; a review environment must faithfully represent the app’s behavior.

Google requires continuously usable, location-independent review credentials, including a reusable way around normal OTP requirements: [Requirements for providing sign in details for review](https://support.google.com/googleplay/android-developer/answer/15748846?hl=en).

### 5. High — Data safety must cover survey and authentication backends

**Evidence:** `policies/FAIRVOICE_PRIVACY_POLICY.md:28–51` describes phone numbers, linked survey responses, financial circumstances, demographic information, survey/device identifiers, IP addresses, and diagnostics. It also identifies SMS providers and Google Play services. `MedicAndroidJavascript.getDeviceInfo()` exposes device/OS and resource details to the hosted app; exposure alone does not prove transmission. The privacy policy already discusses technical information, so its omission is not established.

**Risk:** A “no data collected” declaration based only on native Android permissions would conflict with the documented product. Collection through app-controlled WebViews is within Data safety scope. Actual survey forms, device-identifier semantics, provider contracts, logs, and retention jobs must establish the final answers.

**Action:** Reconcile the Console form against each deployed survey/backend and SDK. Assess phone numbers, user IDs, financial/personal information, diagnostics and device IDs based on actual processing. Distinguish service-provider processing from policy-defined sharing and evaluate applicable exceptions. Verify that actual retention/deletion matches the concrete periods promised in the policy. Do not infer that absence of GPS permission proves every hosted form avoids location-related questions or IP-derived location.

See [Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en) and [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en).

### 6. Medium, conditional — account deletion requirements depend on hosted account creation

**Evidence:** The privacy policy says organizations provision accounts and provides a deletion contact process (`policies/FAIRVOICE_PRIVACY_POLICY.md:124–132`). No dedicated native deletion action was found. Hosted authentication/account screens are outside this repository.

**Risk:** If any hosted screen creates an account, or the app directs users to registration elsewhere, Google’s account-creation-triggered deletion requirement applies. Existing administrator-provisioned accounts alone do not establish that trigger. Email-based deletion requests can be acceptable; a native deletion API is not inherently required.

**Action:** Inspect all reachable registration paths. If the requirement applies, provide an easily discoverable in-app request path and a public deletion resource in Play Console. The existing policy can be used if its deletion section is prominent and actionable. Confirm that organizational approval is identity/authority verification rather than an arbitrary barrier to legitimate deletion.

See [Google Play account deletion requirements](https://support.google.com/googleplay/android-developer/answer/13327111?hl=en).

## Important checks and concerns not established as current violations

- **Privacy policy link exists.** `src/fairvoice/res/layout/fairvoice_login_overlay.xml:90–99` and `FairvoiceLoginOverlay.java:42–45` expose the policy from the login overlay. Its URL is configured in `src/fairvoice/res/values/strings.xml`. Verify public access without login or geographic restrictions and that the served HTML matches the checked-in document. Check access after login as well, because the native link disappears with the overlay; the hosted app may provide its own link. The repository alone does not establish a missing in-app privacy policy. [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en).
- **Restricted SMS permissions are absent from the app manifests.** `SEND_SMS` in the base manifest is commented out. SMS Retriever and Phone Number Hint are not general SMS inbox access. Do not report the dormant `SmsSender` implementation as proof that this release requests restricted SMS permissions. Confirm the final merged release manifest after dependency merging.
- **Location is explicitly disabled in the WebView.** `EmbeddedBrowserActivity` disables geolocation before navigation and denies prompts without retaining a grant. No native location permission is declared. Any contrary concern needs evidence from hosted forms or backend processing.
- **Current target configuration meets the published submission target requirement.** The configured target in `build.gradle` meets Google’s current requirement; no target-version blocker was identified. Validate the actual release artifact. [Target API requirements](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en).
- **WebView bridge trust needs a focused runtime check.** Fairvoice uses `RoutedSettingsStore` with origin checks, and `UrlHandler` removes the native bridge for authentication pages and toggles it on navigation. These protections mean the legacy unrestricted `SettingsStore.getUrlToLoad()` and regex-based `Utils.isUrlRelated()` are not sufficient evidence of a current Fairvoice exploit. Check redirects and third-party iframes: `addJavascriptInterface` is exposed to frames, and trust decisions based on the top-level origin do not alone establish frame safety. No hostile frame or exploitable navigation was demonstrated here. Google specifically restricts bridges exposed to untrusted content: [Device and network abuse](https://support.google.com/googleplay/android-developer/answer/16559646) and [JavaScript interface remediation](https://support.google.com/faqs/answer/9095419?hl=en).
- **Health declaration must reflect Fairvoice’s actual content.** The inherited MRDT bridge and CHT ancestry do not alone establish a medical product. Complete the required declaration based on deployed features/data, including the “no health features” answer if accurate. [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291?hl=en).
- **A WebView wrapper is not automatically prohibited.** Check that the app has permission to display hosted content and that the reviewer account demonstrates useful survey workflows. No evidence of affiliate spam or unauthorized website wrapping was found. [Developer Program Policy](https://support.google.com/googleplay/android-developer/answer/18265346).

## Recommended release order

1. Fix the missing deep-link activity and older-Android attachment path; handle unavailable external-link apps.
2. Exercise the signed release build on an older supported device and a current Android device: fresh install, manual/phone login, app links, survey completion, attachments, privacy link, and offline/recovery behavior.
3. Validate reusable review credentials and representative synthetic content.
4. Reconcile the public policy, actual backend behavior, and Console Data safety/deletion/health declarations.
5. Inspect the final merged manifest and uploaded bundle, then review Play’s pre-launch report. Source inspection alone cannot certify store acceptance.
