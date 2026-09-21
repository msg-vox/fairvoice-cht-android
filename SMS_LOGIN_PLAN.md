# Fairvoice Automated SMS Login Implementation Plan

## Goal

When the Fairvoice Android app opens, preserve the current experience if the CHT session is valid. If CHT presents its logged-out route, automatically:

1. Read and normalize the phone numbers exposed by the handset's active SIM subscriptions.
2. Find a number allowed by the Fairvoice identity provider and request an SMS challenge.
3. Retrieve the matching SMS through Google's SMS Retriever API.
4. Submit the authentication code to the server.
5. Establish the normal CHT WebView session and continue into the app.

After the initial Android phone-permission grant, the flow requires no routine user input. An explicit logout suppresses automatic login until the app is closed and reopened. Failures show a diagnostic screen from which the user can upload a redacted report and retry the complete flow.

The implementation is limited to the `fairvoice` product flavor. Other flavors retain their current OIDC Custom Tab behavior and permissions.

## Architecture and Server Contract

The Android app must not automate Rauthy by searching for button text or manipulating its rendered DOM. The current OIDC flow opens Rauthy in a Chrome Custom Tab, whose contents cannot be inspected or filled by this app. Instead, CHT will expose stable same-origin endpoints backed by the existing Fairvoice/Rauthy SMS provider.

### Start a challenge

`POST /medic/login/oidc/sms/start`

Request:

```json
{
  "phone_number": "+441234567890"
}
```

Successful response:

```json
{
  "challenge_id": "opaque-challenge-id",
  "expires_in": 300
}
```

The server rejects numbers outside the IdP allowlist using a stable machine-readable error code. It must rate-limit requests by phone number and client/network source. The Android client tries discovered numbers sequentially, with the default SMS subscription first, and stops after the first accepted challenge.

### Verify the SMS code

`POST /medic/login/oidc/sms/verify`

Request:

```json
{
  "challenge_id": "opaque-challenge-id",
  "code": "123456"
}
```

Successful response:

```json
{
  "completion_token": "opaque-single-use-token",
  "expires_in": 60
}
```

The completion token must be short-lived, single-use, and bound to the verified challenge. Invalid, expired, replayed, and rate-limited verification attempts return distinct machine-readable error codes without returning secrets.

### Complete the CHT session

`POST /medic/login/oidc/sms/complete`

The Android app posts the completion token to this endpoint inside the CHT WebView. The endpoint consumes the token, establishes the normal CHT authenticated session cookie, and redirects to the usual application route. The token is carried in the POST body rather than a URL query string.

### Upload diagnostics

`POST /medic/login/oidc/sms/diagnostics`

The endpoint accepts a redacted structured report and returns a short `reference_id` that the user can relay to an administrator. Reports may include:

- App version, build type, and flavor.
- Android API level, device manufacturer, and model.
- Current login stage and stable error code.
- Phone-permission, network, and Google Play Services state.
- Count of active subscriptions and count of usable normalized numbers.
- Attempt count and non-secret timestamps/durations.

Reports must exclude phone numbers, SMS bodies, OTPs, challenge IDs, completion tokens, cookies, authorization headers, and personal CHT content.

### SMS format

The IdP must send a message no longer than 140 bytes containing the code, a challenge correlation value, and the 11-character SMS Retriever hash for the installed signing certificate:

```text
<#> Fairvoice code: 123456
Challenge: ABC123
APP_HASH_11
```

Configure and test the hashes for every distributed Fairvoice signing identity, including staging and production. Debug builds need their own hash when used for end-to-end development.

## Implementation Chunks

### Chunk 1: Server contract and staging fixture

Implement the four endpoints and SMS template before connecting the Android flow. This gives the app a stable interface and allows client work to proceed against a deterministic staging service or mock server.

Deliverables:

- Challenge creation delegates to the Fairvoice/Rauthy allowlist and SMS provider.
- Verification exchanges a valid OTP for a single-use completion token.
- Completion creates the same CHT session produced by the existing OIDC login.
- Diagnostic upload returns a human-readable reference ID.
- Structured error codes cover unknown number, throttling, invalid code, expired challenge, expired/replayed completion token, and temporary service failure.
- The CHT logout flow redirects to the login route with an explicit marker such as `?explicit_logout=1`.
- Contract tests cover success, expiry, replay prevention, enumeration/rate-limit protections, and diagnostic redaction.

Exit criteria:

- A command-line test can start and verify a staging challenge, then use the completion token exactly once to receive a valid CHT session.
- A correctly signed Fairvoice test build receives the staging SMS through SMS Retriever.

### Chunk 2: Fairvoice feature boundary and dependencies

Add the feature scaffolding without changing startup behavior.

Deliverables:

- Add a build flag such as `SMS_AUTO_LOGIN_ENABLED`, defaulting to `false` and overridden to `true` for `fairvoice`.
- Add `com.google.android.gms:play-services-auth-api-phone:18.3.1`.
- Declare `READ_PHONE_NUMBERS` and `READ_PHONE_STATE` only in `src/fairvoice/AndroidManifest.xml`.
- Declare telephony as optional so installation remains possible on unsupported hardware and produces a diagnostic failure at runtime.
- Add Fairvoice-specific endpoint paths, timeouts, retry limits, and SMS parsing rules as resources or immutable configuration rather than scattering constants through activities.
- Introduce stable, non-secret login stages and error codes shared by logging, diagnostics, and UI.

Validation:

- Build the Fairvoice debug and release variants.
- Verify a non-Fairvoice merged manifest contains neither new phone permission.
- Run lint, Checkstyle, and PMD for the scaffolding.

### Chunk 3: Phone permission and subscription discovery

Implement a small phone-number source independent of activities and network code.

Deliverables:

- Add a one-time prominent disclosure followed by the Android runtime request for both phone permissions.
- Enumerate active subscriptions on supported Android versions.
- Read each carrier-exposed line number using `SubscriptionManager.getPhoneNumber` on API 33+ and the compatible subscription-scoped API on older versions.
- Order candidates with the default SMS subscription first, followed by remaining active subscriptions in SIM-slot order.
- Normalize candidates to E.164 using the subscription country ISO; preserve already valid international numbers and reject ambiguous/unparseable values.
- Remove duplicate normalized values before any network request.
- Return typed outcomes for permission denial, unsupported hardware/API behavior, no active subscription, unavailable carrier number, and normalization failure.
- Keep phone numbers in memory only and ensure `toString`, logs, exceptions, and diagnostic objects cannot reveal them.

Validation:

- Unit-test API-level branches, default-SIM ordering, multiple SIMs, duplicates, country normalization, already international values, missing country information, empty carrier data, permission denial, and telephony exceptions.
- Exercise the disclosure and system permission flow with Robolectric or an instrumentation test.

### Chunk 4: SMS Retriever and message parsing

Implement OTP retrieval independently of the WebView and challenge API.

Deliverables:

- Start SMS Retriever before calling the challenge endpoint so a fast SMS cannot be missed.
- Register the receiver only while a challenge is active and protect it with the Google Play Services SMS Retriever sender permission.
- Parse the exact Fairvoice message structure and require both a valid code and matching challenge correlation value.
- Reject unrelated, malformed, duplicated, or stale messages.
- Enforce the server-provided challenge expiry, with an upper bound matching SMS Retriever's five-minute listening window.
- Unregister/stop on success, timeout, cancellation, retry, activity destruction, or app shutdown.
- Never persist or log the SMS body or extracted code.

Validation:

- Unit-test valid, malformed, unrelated, duplicate, mismatched, and expired messages.
- Test receiver registration and cleanup across foreground/background transitions and activity recreation.
- Verify spoofed broadcasts that lack the required sender permission are not accepted.

### Chunk 5: Login API client and coordinator

Create a lifecycle-aware coordinator that owns one complete login attempt. Keep it independent of specific UI widgets so it can be tested without a live WebView.

Deliverables:

- Add typed request/response models and an HTTP client for the start, verify, and diagnostic endpoints.
- Define states such as `IDLE`, `DISCOVERING_NUMBERS`, `STARTING_CHALLENGE`, `WAITING_FOR_SMS`, `VERIFYING_CODE`, `COMPLETING_SESSION`, `AUTHENTICATED`, `FAILED`, and `SUPPRESSED_AFTER_LOGOUT`.
- Permit only one active attempt. Coalesce duplicate login-page callbacks and duplicate broadcasts.
- Try normalized phone candidates sequentially until the server accepts one; stop immediately after an accepted challenge.
- Pass the accepted challenge to SMS Retriever, submit the matching code once, and deliver the completion token to the WebView layer.
- Map connectivity, HTTP, parsing, timeout, cancellation, and server failures to stable diagnostic error codes.
- Keep all credentials and identifiers in memory, clear them at terminal states, and redact request/response logging.
- Make “Retry login” cancel and clear the current attempt before creating a new one from number discovery.

Validation:

- Unit-test every state transition, duplicate events, cancellation, timeout, unknown numbers before a valid later SIM, all-number rejection, rate limiting, invalid/expired code, token expiry, and successful completion.
- Use a fake API client, fake clock, fake number source, and fake SMS source so state tests are deterministic.

### Chunk 6: WebView integration and session completion

Connect the coordinator to the existing `EmbeddedBrowserActivity` and `UrlHandler` after its lower-level components are tested.

Deliverables:

- Detect the CHT logged-out route in `UrlHandler` and notify the activity/coordinator after the page is ready.
- If a valid session loads the normal CHT application, preserve current startup and recent-navigation behavior without starting SMS login.
- When logged out and not suppressed, start one automatic attempt.
- Submit the completion token with `WebView.postUrl` to `/medic/login/oidc/sms/complete`; do not put it in navigation history or a query string.
- Treat arrival at the normal authenticated CHT route as success and clear all transient login data.
- Detect `explicit_logout=1`, cancel any active work, and suppress automatic login for the remainder of that app process. A cold app launch clears suppression.
- Allow a non-explicit session expiry to initiate a fresh attempt, while preventing redirect loops through attempt limits and state checks.
- Leave the existing Custom Tab OIDC handling unchanged for every non-Fairvoice flavor.

Validation:

- Test valid-session bypass, first logged-out load, duplicate `onPageFinished` calls, successful completion redirect, invalid completion token, ordinary session expiry, explicit logout, process restart after logout, and non-Fairvoice OIDC navigation.
- Confirm secrets never appear in WebView URLs, saved recent URLs, Android intents, browser history, or logs.

### Chunk 7: Diagnostic and retry screen

Add the blocking failure experience requested for devices that cannot complete unattended login.

Deliverables:

- Show a concise explanation, stable error code, current stage, and guidance to relay the resulting reference ID to an administrator.
- Add “Send diagnostics,” which constructs a redacted report, posts it only after the button is pressed, and displays the returned reference ID.
- Add “Retry login,” which closes the diagnostic state and restarts the complete flow from phone permission/number discovery.
- Disable duplicate submissions while an upload is in progress and handle offline or failed uploads without losing the local error code.
- Make the UI accessible and add user-facing strings to the normal resource system.

Validation:

- Test report redaction field by field.
- Test successful upload, failed upload, offline behavior, duplicate taps, activity recreation, retry, and missing diagnostic endpoint responses.

### Chunk 8: End-to-end hardening and rollout

Complete cross-component validation with real signing identities and staging services.

Deliverables:

- Add server/client correlation using non-secret request IDs while preserving credential redaction.
- Document how to calculate and rotate the SMS Retriever hash when the package name or signing certificate changes.
- Add operational monitoring for challenge sends, delivery timeouts, verification failures, rate limits, completion failures, and diagnostic uploads without recording phone numbers or OTPs.
- Confirm application backup excludes transient authentication state.
- Review release behavior when Google Play Services is missing or outdated; route those cases directly to the diagnostic screen.
- Roll out to a small staging device group before production and watch aggregate failure stages and SMS delivery latency.

End-to-end acceptance scenarios:

- Existing valid session opens CHT normally and sends no SMS.
- First use requests phone access once, then completes login without further interaction.
- Default SIM is allowed and logs in successfully.
- Default SIM is not allowed but a later active SIM is allowed and logs in successfully.
- No SIM number is exposed and the diagnostic screen reports a safe, actionable error.
- SMS is delayed, malformed, duplicated, or never arrives.
- OTP and completion token expiry/replay are rejected.
- Explicit logout remains logged out until a cold relaunch.
- Diagnostic upload returns a reference ID and contains no secret or phone number.
- Retry starts a clean challenge and can succeed after a prior failure.
- Non-Fairvoice flavors retain their existing login behavior and permission set.

## Security and Operational Requirements

- Use HTTPS only and the existing trusted CHT origin; do not relax WebView certificate or mixed-content checks.
- Do not add `READ_SMS` or `RECEIVE_SMS`. SMS Retriever provides the one-time message without broad inbox access.
- Treat OTPs, challenge IDs, completion tokens, and session cookies as credentials: memory only, shortest practical lifetime, no logging, no persistence, and immediate clearing after use.
- Rate-limit start and verification endpoints and invalidate older challenges when a replacement is issued.
- Do not expose whether a phone number is registered in user-facing error text. Machine-readable rejection used for multi-SIM iteration must be protected by the same rate controls and must not return account information.
- Ensure completion tokens cannot be exchanged for a different CHT tenant or environment.
- Keep remote WebView debugging restricted to debug builds while touching authentication flows.

## Completion Criteria

The feature is complete when all automated checks pass and a production-signed-equivalent Fairvoice staging build completes every acceptance scenario above on supported single- and multi-SIM devices. The release must also demonstrate that other product flavors have unchanged manifests and OIDC behavior.

Useful platform references:

- [Automatic SMS verification with SMS Retriever](https://developers.google.com/identity/sms-retriever/overview)
- [SMS Retriever server requirements](https://developers.google.com/identity/sms-retriever/verify)
- [Google Play Services dependency versions](https://developers.google.com/android/guides/setup)
- [Android SubscriptionManager](https://developer.android.com/reference/android/telephony/SubscriptionManager)
