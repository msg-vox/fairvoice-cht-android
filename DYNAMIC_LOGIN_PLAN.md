# Dynamic login routing implementation plan

> Historical implementation plan. Fairvoice is distributed as fresh installs.
> Bundled XML routing, static XML loading, and legacy session migration have
> since been removed. Current routing uses the configured JSON endpoint and
> saved dynamic session snapshots; see DYNAMIC_LOGIN_ROUTING.md.

## Goal and working rules

Implement [DYNAMIC_LOGIN_ROUTING.md](DYNAMIC_LOGIN_ROUTING.md) in the ordered steps below. That document defines the behavior and JSON contract; this document sequences the coding work. Do not implement changes to the authentication handshake or phone-number routing rules.

- Follow `AGENTS.md`: Java only, existing formatting and logging conventions, Robolectric tests for new Java classes, and Conventional Commit messages using `jj commit`.
- Keep network access out of `SettingsStore.in()` and background notification settings lookup.
- Separate the latest downloaded routing table from the snapshot used by an existing session or active login attempt.
- Enable dynamic routing through an optional full URL resource. Only Fairvoice is to opt in initially; do not special-case its name in shared Java code.
- Implement each step with its focused tests before advancing. Suggested commit messages appear below; keep intermediate commits buildable.

## 1. Establish the contract and test fixtures

Tasks:

- Read the current XML, `LoginRouting`, routed settings, coordinator, startup/browser entry points, and their tests before editing.
- Create a complete version 1 JSON test fixture from Fairvoice's XML, including all four backends and all four calling-code routes. Keep backend IDs and provider labels unchanged.
- Correct the existing expectations for calling codes `44` and `33` to match the XML's `staging` destination. Do not change production routing to match the old assertions.
- Add a default empty `login_routing_url` string resource, marked non-translatable. Document that nonempty values must be complete HTTPS URLs without credentials or fragments. Do not invent or ship a placeholder endpoint.

Completion: the fixture represents the current deployed table, the existing routing tests agree with it, and an empty URL leaves every flavor's behavior unchanged.

Suggested commit: `test: establish dynamic login routing fixtures`.

## 2. Parse JSON into the immutable routing model

Tasks:

- Add JSON parsing to `LoginRouting`, sharing model validation with the legacy XML parser. Retain XML loading for non-dynamic flavors and upgrade migration.
- Implement the version, field-type, backend-reference, calling-code, origin, and login-path rules from the design. Accept unknown additive fields for version 1; reject unsupported versions and invalid required values without partial results.
- Preserve `resolve()`, phone-number normalization, provider-label matching, and origin checks. JSON parsing must produce the same destinations as the complete fixture's XML equivalent.

Tests: valid full document; missing/manual-invalid backend; duplicate IDs or calling codes; unknown references; wrong JSON types; unsupported version; unsafe origins or paths; incomplete automatic backends; unknown additive fields; supported and unsupported phone numbers.

Completion: JSON and XML fixtures resolve identically, and invalid JSON never yields a usable routing snapshot.

Suggested commit: `feat: parse versioned login routing JSON`.

## 3. Implement bounded fetching and atomic caching

Tasks:

- Introduce a dedicated fetcher and routing repository with injectable transport, storage, and execution dependencies for deterministic tests. Use existing platform facilities unless a new dependency is demonstrably required.
- Expose synchronous local reads and asynchronous refresh results. Distinguish valid data, missing data, and errors; never represent a configured-but-unavailable table as routing being disabled.
- Implement unauthenticated HTTPS GET, JSON content-type validation, normal TLS checks, redirects disabled, a 15-second overall deadline, and a 256 KiB response-body limit enforced while reading. Connection/read timeouts alone must not allow a slow response to exceed the overall deadline.
- Send `If-None-Match` only with the matching endpoint's valid cached document. Accept `200` after full validation, and `304` only with that cached document. Other statuses and malformed responses fail the refresh.
- Atomically persist the validated document with endpoint identity and ETag in app-private storage. Report success only after persistence succeeds; preserve previous data on failure.
- Share concurrent refreshes for the same endpoint. Deliver UI results on the main thread without retaining activities; reject late results for an obsolete endpoint or request generation.
- Do not send WebView cookies, credentials, phone numbers, or OTPs. Log useful failure categories through `MedicLog`, without response bodies or sensitive URLs.

Tests: `200`, valid/invalid `304`, endpoint changes, all transport failures from the design, a slow response, missing or misleading content length, cache corruption, failed/interrupted writes, concurrent callers, and late completions.

Completion: a refresh returns one durable validated snapshot or an explicit error, without damaging the previous cache or blocking the UI thread.

Implementation status: complete in the standalone fetcher/repository layer. `LoginRoutingRepository.in(context)` supplies the process-wide repository; callers retain a cancellable subscription. Endpoint changes deliver a one-shot `CANCELLED` result to obsolete subscribers on the main executor, including when a success is already queued. Explicit subscription cancellation suppresses callbacks not yet claimed; it cannot stop a callback already starting. Callbacks run outside repository/subscription locks. Startup/settings integration remains in the later steps.

Validation after the refresh-resilience review: 36 focused test methods passed in a standalone JVM harness using Android framework classes, with the Robolectric runner removed and logging stubbed. The production deadline remains 15 seconds; blocked-I/O tests inject a shorter deadline. Tests cover saturated networking, retry after stalled calls exit, idle-thread expiry, cancellation, callback reentrancy, and cleanup while fatal errors propagate. PMD and Checkstyle passed. The normal `testFairvoiceDebugUnitTest` run and `make lint flavor=Fairvoice` are blocked by missing Android SDK platform/build-tools packages and unaccepted licenses; the JVM harness does not replace Android/Robolectric validation. This checkout exposes no Unbranded test variant. No deployment endpoint has been configured.

Suggested commit: `feat: fetch and cache dynamic login routing`.

## 4. Persist session snapshots and migrate existing installations

Tasks:

- Add durable session state containing the selected backend ID, login method, pending/completed state, and its routing snapshot. Persist related state together so a process interruption cannot combine a selection with another table.
- Bind `RoutedSettingsStore` to that snapshot rather than resolving existing selections against the newest downloaded table. Keep the latest-table cache separate.
- For upgrades with a valid legacy completed selection and no migrated snapshot, seed the session snapshot from bundled XML. Make migration idempotent. Fresh installs and pending/invalid legacy selections must pass the online login gate.
- Keep the saved selection as a resumption hint; server session validity remains determined by CHT. Preserve origin-scoped web data and the existing rules for restoring last URLs.
- Adapt synchronous settings lookup to expose an explicit routing-unavailable state when dynamic routing is configured but no usable local snapshot exists. Startup must gate this state; notification code must skip destination-dependent work safely, without network access, selection clearing, or branded fallback.
- Changing the configured endpoint invalidates the latest-table cache's revalidation context but preserves a completed session snapshot. A failed refresh must not erase that session.

Tests: offline completed session, pending selection, invalid legacy IDs/methods, repeated migration, process restart, interrupted session-state writes, removed/changed backends in the latest table, endpoint change, and notification lookup with no local routing.

Completion: an existing session keeps its original deployment across refreshes, restarts, and upgrades; fresh installations cannot use legacy XML to start a login.

Suggested commit: `feat: preserve routed sessions across routing updates`.

## 5. Gate startup and direct browser entry

Tasks:

- Add a shared readiness flow used before browser/coordinator initialization by both startup and direct `EmbeddedBrowserActivity` entry. Keep existing free-space and domain-verification behavior.
- Resume a completed session immediately using its snapshot, then initiate one background refresh per app launch. A failed background refresh must not cover or interrupt the usable app.
- With no completed session, present a native loading view and refresh before initializing routed browser settings and the login coordinator. Show a concise failure message with Retry on error; never navigate using stale or missing routing.
- Retain request/loading state across activity recreation. Ensure recreation, duplicate launch intents, or late callbacks cannot create multiple browsers or navigate a destroyed activity.

Tests: first launch online/offline, Retry, cached data without a session, completed-session offline launch, direct browser and notification entry, repeated intents, rotation, process recreation, and a refresh completing after activity destruction.

Completion: all entry points obey the same gate, existing offline sessions open immediately, and first login waits for online routing.

Implementation status: complete. Startup preserves its free-space and domain-verification flow and delegates dynamic launches to the same retained native readiness gate used by direct browser/app-link/notification entry. No WebView or login coordinator is initialized while a new login is awaiting online routing. Completed sessions open with their saved snapshot while one background refresh runs. The gate retains loading, failure, and validated snapshot state across activity recreation, defers UI initialization while stopped or after state saving, and cancels its subscription on final destruction. A process restart requires online routing again unless a completed session exists. Flavors without a configured endpoint retain synchronous browser initialization.

Focused Robolectric coverage includes online first login, offline failure and Retry, duplicate intents while loading, rotation without duplicate requests, final destruction and late completion, cached routing without a session, process recreation, stopped-activity completion, and immediate completed-session startup despite background failure. No deployment endpoint has been configured; login-boundary revalidation remains step 6.

Validation: `make test flavor=Fairvoice` passed, including PMD, Checkstyle, SpotBugs, Android lint, debug location-manifest verification, and the complete Fairvoice unit suite (287 tests; 0 skipped; no failures). Device instrumentation was not run for this step.

Suggested commit: `feat: gate browser startup on routing readiness`.

## 6. Revalidate at login boundaries and freeze each attempt

Tasks:

- Route initial choice, reset, and detected reauthentication through one asynchronous login-preparation boundary. Reuse the successful startup refresh only for its immediately following attempt; later attempts require another fetch or revalidation.
- Inspect coordinator initialization, CHT login-page detection, and `resetLogin()` so none can bypass this boundary. Suspend provider automation and new login navigation until preparation succeeds.
- Construct each attempt's settings/coordinator from one immutable validated snapshot. Update browser URL handling, bridge-origin decisions, and navigation listeners together to use that snapshot.
- Preserve the attempt snapshot through phone entry, provider selection, OTP submission, manual fallback, and completion. Background refreshes update only the latest-table cache.
- Use attempt/request generations to ignore callbacks after reset, cancellation, or destruction. Preserve durable completed-session state until a replacement login is deliberately selected; a preparation failure alone must not destroy it.
- On successful authentication, persist the completed session using the attempt's snapshot. Retain the current handshake and origin-scoped cookie behavior.

Tests: manual and automatic login, reset, expired server session, failure/retry, route changes before the next attempt, backend removal, refresh during OTP, fallback within an attempt, stale callbacks, and persisted completion after restart.

Completion: every new login has online-validated routing, while no active attempt changes destinations or trusted origins midway through authentication.

Implementation status: complete. Dynamic coordinators use one asynchronous preparation boundary for initial choice, reset, and CHT login-page reauthentication. The immediately following startup attempt consumes the startup validation; subsequent boundaries refresh through the repository. Preparation blocks automation, app-link navigation, and WebView navigation, with native loading and Retry presentations. Request generations suppress obsolete callbacks, and destruction cancels the subscription.

Each successful preparation constructs settings from its immutable snapshot and updates browser URL handling and bridge-origin decisions together. Phone entry, provider automation, OTP, and manual fallback keep that snapshot. Preparation does not clear the durable completed session, including when its backend disappears; selecting a replacement persists the new pending snapshot atomically, and authentication completes that same session record.

Focused coverage includes startup reuse, reset, expired-session preparation, failure/retry preserving completed state, changed destinations, backend removal, manual fallback without a refresh, stale/reset/destroyed callbacks, and manual completion restored from durable storage. No deployment endpoint has been configured. Device instrumentation remains part of step 7.

Validation: `make test flavor=Fairvoice` passed: all 291 unit tests (0 skipped), PMD, Checkstyle, SpotBugs, Android lint, and debug location-manifest verification. Device instrumentation was not run for this step.

Suggested commit: `feat: revalidate routing before new login attempts`.

## 7. Deploy the endpoint, opt in Fairvoice, and verify

Tasks:

- Coordinate the sms-idp change in its own repository: publish the complete version 1 fixture as an unauthenticated JSON endpoint with ETag support and atomic table updates. The sms-idp source is outside this repository; do not claim deployment from Android-only work.
- Obtain the actual full endpoint URL as a deployment input. Only after it is available and verified, set Fairvoice's resource override. Leave other flavors' resource values empty. Retain legacy XML solely for existing behavior and migration as described above.
- Verify the endpoint's content and revalidation behavior before enabling the Android release. Do not ship a made-up URL or silently substitute an existing backend's sms-idp address.
- Run the repository checks below and record results and environment limitations in the implementation handoff:

```sh
./gradlew testFairvoiceDebugUnitTest
make lint flavor=Fairvoice
make test
make test-ui
make test-ui-gamma
./gradlew connectedFairvoiceDebugAndroidTest
```

- Exercise the existing provider-script instrumentation alongside the new routing lifecycle cases with a controlled endpoint. Verify a routing-table change affects the next login without an APK rebuild, and leaves an existing offline session usable.
- Check startup and notification behavior for unbranded and a non-routing branded flavor. Review the final diff for accidental flavor-specific shared-code logic or authentication-contract changes.

Completion: all applicable checks pass, the actual Fairvoice endpoint is verified, migration and offline use are demonstrated, and other flavors retain their behavior. If endpoint deployment or device infrastructure is unavailable, report the specific unfinished checks rather than declaring release readiness.

Implementation status (2026-11-10): The available Android unit regression checks are complete; endpoint deployment, Fairvoice opt-in, and device verification remain pending. Step 7 is **not complete or release-ready**. No sms-idp checkout or actual routing endpoint URL was supplied. `src/fairvoice/res/values/strings.xml` has no `login_routing_url` override; Fairvoice still inherits the empty default in `src/main/res/values/strings.xml` and continues using bundled XML. No server deployment or production routing change was made.

Added `LoginRoutingLifecycleTest` to exercise the production fetcher, repository, atomic disk cache, session store, and coordinator together with a controlled injected transport. Publishing a changed table while waiting for an OTP updates the latest cache without changing the active attempt's destination, provider label, or SMS origin. Manual fallback keeps that snapshot; reset revalidates the changed table with its ETag and uses it for the next attempt. A completed session restores its original deployment after a cache update, opens offline without a login preparation request, survives failed reauthentication, and changes only when a replacement is selected. These are Robolectric integration checks, not live HTTPS or device evidence.

Added resource-based regressions for unbranded startup with and without a saved server, ordinary branded startup, and notification destinations for both settings modes. They assert no routing-repository access and preservation of settings. Actual flavor APK regression runs remain unavailable because this checkout's `productFlavors` declares only `fairvoice`; additional flavors were not introduced for testing.

Validation on this checkout:

| Command | Result |
| --- | --- |
| `./gradlew testFairvoiceDebugUnitTest` | Passed. The final `make test` rerun includes all 296 unit tests, with zero failures, errors, or skips. |
| `make lint flavor=Fairvoice` | Passed: PMD, Checkstyle, SpotBugs, and Android lint. Also passed in the final `make test`. |
| `make test` | Passed after the new tests: 296 tests, all lint checks, and debug location-manifest verification. |
| `make test-ui` | Cannot run: Gradle task `connectedUnbrandedDebugAndroidTest` does not exist in this Fairvoice-only checkout. |
| `make test-ui-gamma` | Cannot run: Gradle task `connectedMedicmobilegammaDebugAndroidTest` does not exist in this checkout. |
| `./gradlew connectedFairvoiceDebugAndroidTest` | Test APK compiled and packaged, then execution failed with `DeviceException: No connected devices!`. Existing provider-script instrumentation was not executed. |

`adb devices -l` reported no devices. The SDK has no emulator or system image installed, and `/dev/kvm` is absent. Live provider-script execution and the controlled HTTPS endpoint lifecycle, device migration/restart, and offline-session scenarios therefore remain unverified on a device.

Reviewed the routing implementation diff from the pre-step-1 revision through step 6: enabling dynamic behavior is resource-driven, with no brand-name checks or deployment host constants added to shared code. The existing phone-number rules, provider/OTP scripts, authentication handshake, and origin-scoped force-login cookie behavior remain unchanged. This step adds tests and handoff documentation only.

Remaining rollout work, in order:

1. Supply the sms-idp source repository and deployment access, and implement/publish the complete [version 1 fixture](src/test/resources/fairvoice-login-routing-v1.json) there as an unauthenticated JSON endpoint with atomic publication and ETag support. Preserve all four backend IDs and provider labels and all four calling-code routes; `44` and `33` initially route to `staging`.
2. Supply the actual full HTTPS URL and verify normal TLS, an unauthenticated `200` with `application/json` and a valid complete document within the client limits, and a conditional request returning `304` for that document's ETag. No candidate backend sms-idp URL has been substituted for this deployment input.
3. Only after endpoint verification, add the non-translatable `login_routing_url` override under `src/fairvoice/res/values/strings.xml`. Keep the shared default and every other flavor empty; keep the XML for migration and existing non-dynamic behavior.
4. Run the existing provider-script instrumentation and routing lifecycle scenarios on a connected device/emulator with a controlled HTTPS endpoint. Demonstrate a published change affecting the next login without rebuilding, a frozen OTP attempt, migration and restart, and an existing completed session remaining usable offline.
5. Run unbranded, gamma, and another non-routing brand in a checkout defining those variants, then repeat the final command matrix with the verified Fairvoice URL. Record the endpoint and sms-idp deployment revision before calling the rollout complete.

Suggested commit: `feat: enable dynamic login routing for Fairvoice`.

## Final coding-agent handoff

Report the implementation commits, validation results, actual endpoint configuration, and any external deployment prerequisites still outstanding. Keep `DYNAMIC_LOGIN_ROUTING.md` as the design reference and update this checklist if implementation evidence requires a reviewed design change.

Implementation commit references through this handoff:

- Step 1: `24e45708` — complete fixture and optional endpoint resource.
- Step 2: `1d5b3565` — versioned JSON parsing.
- Step 3: `7d5a1bb8` — fetching/cache; resilience follow-up `8d730c54`.
- Step 4: `f6a2c1da` — session snapshots/migration; durable-write follow-up `634f0bab`.
- Step 5: `01d3152b` — startup/browser readiness gate.
- Step 6: `92cb6a69` — login-boundary revalidation and frozen attempts.
- Step 7 preparation: `6cf53ec4` — rollout lifecycle integration and non-routing regressions. The enablement commit remains pending the external prerequisites above.
