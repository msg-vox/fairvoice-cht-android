# Dynamic login routing

## Summary

Use a versioned JSON routing table served by sms-idp. Configure its full HTTPS URL through an optional per-flavor resource, empty by default and populated only for Fairvoice initially.

Preserve offline access for existing authenticated sessions. Require a successful routing fetch or online revalidation before starting a new manual or automatic login.

## Configuration and format

Add a `login_routing_url` string resource. A host-only HTTPS URL is allowed; paths and query strings are optional. An empty value preserves existing flavor behavior. A configured value enables dynamic routing; failure to download must never silently switch that flavor to ordinary branded settings.

Use one complete JSON document containing all destinations currently represented in Fairvoice's XML:

```json
{
  "schemaVersion": 1,
  "manual": "manual",
  "backends": [
    {
      "id": "cote",
      "origin": "https://cote.fairvoice.net",
      "loginPath": "/medic/login",
      "provider": "Fairvoice SMS Cote",
      "authOrigin": "https://auth.fairvoice.net",
      "smsOrigin": "https://users-cote.fairvoice.net/sms-idp/"
    },
    {
      "id": "manual",
      "origin": "https://playstore.fairvoice.net",
      "loginPath": "/medic/login"
    }
  ],
  "routes": [
    { "callingCode": "225", "backend": "cote" }
  ]
}
```

The example is abbreviated. The initial published document must include all current backends and routes.

JSON provides a straightforward server contract while retaining the existing immutable `LoginRouting` model. Keep calling codes as strings and retain the existing phone-number normalization and resolution rules.

Validate the whole document before accepting it:

- Require schema version 1, unique backend IDs and calling codes, and valid backend references.
- Preserve the existing HTTPS-origin and login-path restrictions.
- Require a manual backend without a provider; routed automatic backends require provider, authentication origin, and sms-idp origin.
- Reject unsupported versions, invalid field types, and incomplete documents. Permit unknown additive fields within version 1.

## Startup and login lifecycle

Introduce a routing repository responsible for asynchronous fetching, validation, local persistence, and immutable snapshots. Keep `SettingsStore.in()` synchronous and free of network requests.

Use the following lifecycle:

1. At startup, load validated cached routing and the saved selection.
2. If there is an existing completed login selection, open the selected CHT deployment immediately, including offline. Attempt one background routing refresh.
3. On first installation, or when there is no completed selection, show a native loading screen and fetch routing before creating the routed browser and login coordinator.
4. Before each subsequent new login attempt, including reset or reauthentication, fetch or revalidate routing. A successful startup fetch can serve the immediately following attempt.
5. Freeze the selected routing snapshot throughout that login attempt. Never replace trusted origins or navigation targets midway through authentication.

Treat the saved selection as a resumption hint, not proof of a valid server session. If CHT requires login again, apply the online routing gate.

Persist the routing snapshot used by the selected session separately from the latest downloaded table. Publishing a new destination, changing an existing backend, or removing a route must not silently move an existing session to another deployment. Apply the latest table when the user next logs in.

Handle direct browser launches as well as `StartupActivity` launches through the same readiness gate. Notification code must use locally available session settings and must not trigger network access or initialize a login flow.

On loading failure, show a concise error with Retry. Preserve existing session data and cached routing. A cached table may resume an existing session, but cannot authorize a new login without successful online revalidation.

Retain existing free-space checks and domain-verification behavior.

## Transport, persistence, and rollout

Expose an unauthenticated HTTPS `GET` endpoint returning `application/json`. Send no phone number, OTP, cookies, or login credentials.

Use `ETag` and `If-None-Match` to avoid downloading unchanged documents. Validate entity-tag syntax before caching or sending a validator, with a 4096-character limit. Accept `304 Not Modified` only when the corresponding validated cached document exists. These mechanisms follow [HTTP conditional request semantics](https://www.rfc-editor.org/rfc/rfc9110.html#section-13).

Use a dedicated fetcher with a 15-second overall deadline, a 256 KiB response limit, normal certificate validation, and redirects disabled. Fetch on a worker thread; share concurrent requests and retain loading state across activity recreation. Keep a timed wait independent of transport cancellation, since an interrupted platform call can remain blocked. Limit networking to two concurrent calls and reject excess work promptly rather than queueing behind stalled calls; idle workers expire. Endpoint changes notify obsolete subscribers with a distinct cancellation result rather than leaving them loading or presenting a download error. Fatal execution errors propagate after request cleanup; callbacks run outside repository and subscription locks.

Store the validated document, endpoint identity, and ETag atomically in app-private storage. Keep the previous valid document if fetching, parsing, or persistence fails. An endpoint configuration change invalidates the latest-table cache for fetching purposes without erasing the existing session snapshot.

The configured endpoint is the authority for login destinations. No additional document-signing system is proposed for this version.

Deploy the sms-idp endpoint before releasing the Android change. Convert the current XML into the initial server document, keeping backend IDs stable. Seed an existing installation's session snapshot from the legacy bundled routing during migration, then require online routing for future logins. Retain legacy XML only for that migration; new installations must fetch routing.

The full URL is a per-flavor deployment configuration value. This plan does not prescribe a hostname or endpoint path.

## Verification and acceptance

- Test JSON validation, all existing routing cases, unsupported calling codes, and malformed or incomplete documents.
- Resolve the existing discrepancy where tests expect `44` and `33` to select `cote`, while the XML selects `staging`; preserve the XML's deployed behavior for the initial server document.
- Test first launch, retry, timeout, invalid responses, redirects, oversized responses, `200`, `304`, corrupt caches, and interrupted persistence.
- Verify that existing sessions open offline and that background routing changes cannot alter their selected deployment.
- Verify that new login and reset require online revalidation, and that an in-progress login retains its original snapshot.
- Test process recreation, direct browser entry, notification access, and migration from an existing Fairvoice installation.
- Run Fairvoice unit tests and lint, the existing login instrumentation tests, and the unbranded regression suite.

Acceptance: routing changes take effect for the next login without rebuilding the APK; existing offline sessions remain usable; flavors without a routing URL retain their current behavior.

The `smsOrigin` field is the full HTTPS SMS provider base URL, including its deployment path prefix. Android appends `authorize`, `login/start`, and `login/verify` to this base; a missing trailing slash is normalized. The host, scheme, and credential restrictions still apply.
