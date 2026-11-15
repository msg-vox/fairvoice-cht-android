# Simplified Fairvoice login validation

The implementation follows `approved-plan.md`. Commits use a Conventional
Commit prefix and a step number. Step 5 also contains corrections found while
running the full checks.

## Automated coverage

- Coordinator: routing validation and retry, explicit submission, duplicate
  taps/actions, navigation and attempt isolation, buffered SMS, retrieval startup
  failure and expiry, provider errors, editable provider recovery, navigation
  errors, explicit manual-server selection, and retained-session account checks.
- Native UI: typed and suggested numbers, cancelled/unavailable suggestions,
  national/international numbers, live country updates, unsupported numbers,
  privacy, routing status, persistent errors, rotation during a pending attempt,
  completed-session reopening, and native-bridge isolation during backend changes.
- Reset: waits for cookie removal before restarting, clears the pending selection,
  retires late callbacks, and does not clear WebView cache or WebStorage databases.
- Real-WebView fixtures: exact provider selection; hidden, disabled and ambiguous
  providers; phone-first submission through CHT/provider pages; automatic code
  submission; an HTTP 401 wrong-code form; and completion after typing a corrected
  code. Requests in the journey are intercepted and use synthetic HTML and codes.
  These tests do not establish compatibility with a live provider or SMS delivery.

Run the full local checks:

```sh
make test flavor=Fairvoice
./gradlew connectedFairvoiceDebugAndroidTest -Pabi=x86_64
```

The approved plan also requests `make test flavor=Unbranded`. That command was
attempted, but this checkout declares only the `fairvoice` product flavor:
Gradle reports that `spotbugsUnbrandedDebug` does not exist. Shared-flavor
regression testing therefore remains unavailable in this checkout.

Instrumentation can be built without a device with
`./gradlew assembleFairvoiceDebugAndroidTest -Pabi=x86_64`.

## Results in this workspace

- `make test flavor=Fairvoice`: passed all 320 JVM tests, with no failures or
  skips; PMD, Checkstyle, SpotBugs, Android lint, and manifest checks also passed.
- `./gradlew assembleFairvoiceDebug assembleFairvoiceDebugAndroidTest -Pabi=x86_64`:
  both APK builds passed.
- `./gradlew connectedFairvoiceDebugAndroidTest -Pabi=x86_64`: built successfully
  through packaging, then stopped with `DeviceException: No connected devices!`.
- `make test flavor=Unbranded`: unavailable because this checkout does not
  declare the Unbranded flavor, as described above.

## Device checks required before publishing

No Android device was attached in the implementation workspace. Its container
also lacked `/dev/kvm`. Instrumentation execution and live-device checks remain
required; JVM tests and APK compilation cannot replace them.

Use authorized test accounts and the installed app's signing hash. Do not record
phone numbers, codes, cookies, or full OIDC URLs in test evidence.

1. On a device with working Google Play services and the sender template from
   `FAIRVOICE_SMS_RETRIEVER.md`, enter a supported number, tap **Send code** once,
   and verify automatic completion. Repeat using **Use this phone’s number**;
   choosing a suggestion must only fill the form.
2. On a device without Google Play services, type a number and request a code.
   Type the code on the selected provider. Confirm the server never switches to
   the configured manual destination unless **Use manual login** is tapped.
3. Let retrieval expire. Enter a wrong code, verify the provider error remains
   visible, then enter a valid code and complete on the same server.
4. Disconnect the network during redirects. Verify a persistent error with
   **Try again** and **Use manual login**. Retry must return to phone entry and
   require another explicit **Send code**.
5. Rotate during phone entry and during verification, and interrupt/reopen the
   app. Confirm an interrupted transaction restarts at phone entry without
   silently requesting another SMS.
6. Reopen a completed session offline. Confirm immediate access to its cached
   application. Reset login, sign back into the same deployment, and verify its
   existing offline databases remain available.
7. Retain a provider session for a different test account. Request login with
   another supported number and verify that account cannot be silently accepted
   before the requested phone step has been submitted.
