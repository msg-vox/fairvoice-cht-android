# Separate server login plan

> Historical implementation plan. Fairvoice is distributed as fresh installs.
> Bundled XML routing, static XML loading, and legacy session migration have
> since been removed. Current routing uses the configured JSON endpoint and
> saved dynamic session snapshots; see DYNAMIC_LOGIN_ROUTING.md.

Status: implementation steps 1–5 are complete. Local regression verification is recorded below; deployment/device acceptance remains a rollout prerequisite.

## Implementation record (2026-10-30)

- `src/fairvoice/res/xml/login_routing.xml` owns the three backend origins, login paths, provider labels, authentication origins, calling-code routes and manual destination. The empty shared resource disables routing for other flavors. `LoginRouting` parses and validates an immutable configuration.
- `FairvoiceLoginCoordinator` now starts with native method selection and a pre-authentication phone state. `FairvoicePhoneNumberFlow` reuses the hint, country picker and editable confirmation before any backend request. Explicit international numbers update the country and require confirmation when it changes. Unsupported numbers stay in the dialog with a manual-login option.
- `RoutedSettingsStore` persists the backend ID, method and a pending-login flag, never the number or OIDC URLs. Completed sessions restore the selected origin. Interrupted attempts, unknown stored IDs and installations without routing metadata return to native choices. This includes migration from staging. Last-URL caches exclude authentication/logout URLs and are invalidated on selection changes. Activity, WebView URL handling, incoming intents and notification links use the effective backend.
- Automatic provider detection and clicking share one exact-label rule, allowing Rauthy's `Login: ` wrapper and normalized whitespace. Only one visible, enabled match can be clicked. Missing/ambiguous matches show a recoverable error and navigate to manual login. Automation accepts only configured HTTPS origins and known authentication paths; the native bridge is removed on provider pages.
- All manual-login actions navigate to the configured Playstore login and invalidate pending phone/SMS/script work. Reset clears the attempt and returns to native choices. The confirmed number is submitted once, after starting SMS retrieval. Reset is the way to change a number after SSO begins, and starts a fresh transaction.
- Account switching preserves origin-scoped WebView storage. The observed CHT login script honors `login=force`, so new attempts set that cookie on the selected backend. Rauthy authorization requests add `prompt=login` and `max_age=0`, preserving state, nonce and callback parameters. Automatic completion that skips submission of the confirmed phone is rejected. No blanket cookie, WebStorage or offline database deletion is performed.

### Local verification

- Final Fairvoice debug and release JVM suites each passed all 239 tests. The Unbranded regression suite also passed before the final notification change, and the notification regression subsequently passed for both flavors.
- `make lint flavor=Fairvoice` passed, including PMD, Checkstyle, SpotBugs and Android lint. Existing obsolete SDK guards and the receiver registration overload were corrected without suppressions; the manifest now explicitly preserves its existing lack of RTL support.
- Eighteen standalone JavaScript matcher scenarios passed using the production Java script-generator method with a stubbed DOM, including multiple labels, missing/duplicate/disabled/hidden matches and quoted/escaped labels. This does not replace real-WebView execution.
- `compileFairvoiceDebugAndroidTestJavaWithJavac` passed. `LoginProviderScriptTest` executes detection and clicking against multiple providers, absent/duplicate matches, hidden/disabled controls and whitespace variants in a real WebView. It is compiled but has not been executed on a device here.
- The all-flavor `make test` run passed its lint stages and completed Fairvoice debug/release tests. The remaining flavor matrix was stopped at the user’s request to limit verification to Fairvoice. The run used a temporary Gradle init script to parallelize test classes, without changing repository build settings.

### Deployment observations and outstanding acceptance

Public read-only checks on 2026-10-30 found:

| Check | Observation |
| --- | --- |
| Côte `/medic/login` | HTTPS 200; SSO control present |
| HREDD `/medic/login` | HTTPS 200; SSO control present |
| Both `/medic/login/oidc/authorize` entry points | Rauthy at `https://auth.fairvoice.net`; each advertised its own `https://<backend>/medic/login/oidc` callback |
| Public Rauthy page | Advertised both `Fairvoice SMS Cote` and `Fairvoice SMS HREDD` |
| Playstore | `playstore.fairvoice.net` did not resolve from this environment |

These checks do not establish successful OIDC callback exchange, the live SMS IdP route, SMS compatibility, or account-switch behavior. Further auth-asset requests received HTTP 429, so probing stopped. An attempted browser download also timed out. No phone number was submitted to a server and no SMS was requested.

Before rollout: provision/verify Playstore DNS, HTTPS and ordinary credential login; confirm each provider reaches the configured `https://sms-idp.fairvoice.net` origin; execute all four automatic routes with designated test accounts; verify SMS completion and the returned application/account; exercise existing Rauthy/CHT sessions, account switching, method switching, interruptions, timeouts and network errors. There is no attached Android device/emulator in this environment. Run the new WebView tests with `./gradlew connectedFairvoiceDebugAndroidTest`, and complete the existing applicable device suites. Do not release until this acceptance passes.

## Required routing

All backend URLs use HTTPS.

| Login method | Number country code | Backend | Rauthy provider button |
| --- | --- | --- | --- |
| Automatic | Côte d’Ivoire (+225) | https://cote.fairvoice.net | Fairvoice SMS Cote |
| Automatic | India (+91) | https://hredd.fairvoice.net | Fairvoice SMS HREDD |
| Automatic | UK (+44) | https://cote.fairvoice.net | Fairvoice SMS Cote |
| Automatic | France (+33) | https://cote.fairvoice.net | Fairvoice SMS Cote |
| Manual | Any / not requested | https://playstore.fairvoice.net | None; ordinary web login |

“Manual” means choosing the manual login method. Typing a phone number instead of using Android’s phone-number hint is still automatic login and must use the country-code mapping.

## Original implementation and required ordering change

`src/fairvoice/res/values/strings.xml` originally set the backend to `cht-staging.fairvoice.net`. `FairvoiceLoginCoordinator` also hardcoded that host for page classification and reset navigation. Its Rauthy JavaScript selects the first button containing “fairvoice”, which cannot distinguish these providers.

`FairvoicePhoneNumberFlow` originally requested a number only after the SMS provider’s phone form is reached. That is too late to select the backend that starts the OIDC transaction. Move phone selection and confirmation ahead of backend navigation and Rauthy selection. Reuse the existing phone hint, country picker, normalization and editable confirmation UI.

`EmbeddedBrowserActivity` captures `settings.getAppUrl()` during creation and uses it when restoring navigation. Routing must update the application’s effective backend, not merely call `WebView.loadUrl` on a different host.

## Implementation steps

### 1. Define configuration and a routing model

Add flavor-owned configuration under `src/fairvoice/res/xml/` containing backend IDs, HTTPS origins, login paths, optional Rauthy provider labels, the calling-code mapping, and the fixed manual backend ID. Keep partner values out of shared Java code; enable this behavior only for the Fairvoice flavor through configuration.

Introduce a small Java configuration/parser and resolver with corresponding Robolectric tests. Validate duplicate mappings, unknown backend references, HTTPS origins and required provider labels for automatic routes. Represent manual login explicitly without an SSO provider. Keep the configuration immutable during a login attempt.

Resolve using the calling code of the final normalized international number. Use the selected country to interpret national-format input. An explicit international prefix takes precedence; update the displayed country or require confirmation when it disagrees with the picker. SIM/network/locale information remains a suggestion, never the routing authority.

### 2. Collect the number before starting SSO

Add a pre-authentication phone-entry state to `FairvoiceLoginCoordinator`. Decouple `FairvoicePhoneNumberFlow`’s initial hint and confirmation from `isPhoneFormCurrent` and use an attempt token while no provider page exists.

Flow: choose automatic login → select or enter number → normalize and confirm → resolve backend → open that backend’s login page → click its SSO entry → choose its configured Rauthy provider → fill and submit the previously confirmed number → existing SMS retrieval/code verification → return to the selected backend.

Keep the confirmed number in memory for the attempt and do not prompt twice. Start SMS retrieval immediately before requesting the SMS, retaining existing timeout handling. Changing the number after SSO has begun must cancel the old attempt and start a fresh backend/OIDC transaction; never reuse its state or callback URL.

For unsupported or invalid numbers, stay on number entry with an actionable error and an explicit manual-login option. Do not silently route unsupported prefixes to a default server.

### 3. Make backend selection consistent across the app

Trace the settings-store factory, startup navigation, `EmbeddedBrowserActivity`, `UrlHandler`, cached last URL, logout/reset, notification navigation, and other consumers of the configured app URL. Provide one effective-backend source for Fairvoice, while preserving other flavors’ settings behavior.

Persist the selected backend ID and login method, not the phone number or OIDC URLs. Restore an authenticated session against its selected backend on restart. Validate stored IDs against configuration. Scope or invalidate last-URL caches when the backend changes, and update activity state before navigation so callbacks cannot restore the old origin.

For existing staging installations, invalidate staging navigation and present login choices on migration; do not treat an old staging session as a session on a production backend. Proposed fresh-install behavior: show native login choices before initiating any SSO; the manual backend is the fixed fallback application origin.

Retain origin-isolated web data where possible. Audit shared authentication cookies and account-switch behavior so a previous Rauthy session cannot skip the intended provider or account selection. Decide any targeted auth-session cleanup from observed server behavior; avoid indiscriminately deleting offline CHT data.

### 4. Select the correct Rauthy provider

Generate provider-detection and click scripts from the active backend configuration, using properly encoded JavaScript string values. Match the complete configured label with normalized whitespace, rather than a substring. Require one visible, enabled match; missing or ambiguous buttons produce a recoverable error instead of clicking another provider.

Use the same matching rule for detection and execution. Preserve existing attempt/navigation guards and once-only submission behavior. Classify CHT pages and success redirects against the active backend’s exact HTTPS origin. Review `UrlHandler` and coordinator authentication-host allowlists together; backend configuration must not enable automation on arbitrary pages.

Confirm each deployment’s actual Rauthy origin, SMS IdP origin, login path and registered callback before implementation acceptance. Existing code references `auth.fairvoice.net` and `sms-idp.fairvoice.net`; this plan does not assume live deployments have been verified. Add per-backend auth origins if they differ.

### 5. Route every manual-login entry consistently

Choosing manual login loads the configured login page on `playstore.fairvoice.net` and disables provider clicking, phone submission and SMS retrieval. Audit the initial manual choice, in-progress “continue manually” action, phone dialog fallback and timeout paths: none should accidentally expose manual login on the previously selected automatic backend.

Cancel pending scripts/listeners and invalidate attempt tokens before switching. Reset returns to method selection; a subsequent automatic attempt collects and resolves its number again. Back/cancel must not resume an abandoned authentication transaction from WebView history.

## Verification

- Resolver tests: all four prefixes, national numbers with a selected country, explicit international-prefix conflicts, edited hints, invalid numbers, unsupported prefixes and invalid configuration.
- Coordinator/script tests: each exact provider, multiple Fairvoice buttons, absent/ambiguous buttons, repeated callbacks, stale callbacks after backend changes, unexpected origins, reset and cancellation.
- Phone/UI tests: hint success and cancellation, unavailable Play Services, typed numbers, number confirmation before backend navigation, one SMS request per attempt and edits that change the destination.
- Settings/activity tests: manual routing from every entry point, restart, authenticated-session restoration, logout, stale cached URLs, staging migration and unchanged non-Fairvoice behavior.
- Device acceptance on each deployed backend: all four automatic routes, SMS completion, correct returned application/account, manual credentials on playstore without SSO, network failures and switching methods/accounts.

Run `make test` and the applicable Fairvoice unit/lint targets from the Makefile, plus unbranded regression checks. Extend instrumentation coverage where practical; perform live SMS/server acceptance with designated test accounts. Documentation-only planning does not require runtime tests.

## Review decisions and deployment prerequisites

Proposed defaults for approval: unsupported prefixes block automatic login with an explicit manual option; explicit international numbers determine routing; every manual fallback goes to playstore; reset returns to method selection; staging sessions require a new login.

Before rollout, verify HTTPS availability, backend login routes, exact provider labels, OIDC client redirect registrations and SMS provider compatibility for both automatic backends. Confirm that playstore exposes the intended ordinary credential login. Server-side configuration may be required alongside the Android work.

Implement in reviewable stages: configuration/resolver, pre-SSO number collection, effective-backend persistence and navigation, provider/manual flow integration, then regression and live acceptance. Release only after the complete routing flow passes acceptance; partial routing changes should not ship independently.
