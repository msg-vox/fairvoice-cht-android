# Plan: remove location collection

## Goal and scope

Remove device location collection and its Android permissions across every product flavor in future app versions. These builds must never request location access, open a location disclosure/settings flow, or deliver device coordinates through WebView geolocation. This document records the implementation plan and progress. Steps 1–3 are implemented; the verification status and remaining environment-dependent checks are recorded below.

Surveys are guaranteed not to attempt location collection. No survey audit, CHT Core deployment changes, or compatibility bridge is required. Existing installed versions, installed-base migration, historical coordinates, attachment metadata, and backend/IP-derived location are outside this plan's scope.

## Original implementation (before removal)

| Area | Source and behavior |
| --- | --- |
| Android declarations | `src/main/AndroidManifest.xml` declares `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, three optional `android.hardware.location*` features, and `RequestLocationPermissionActivity`. |
| Native permission flow | `EmbeddedBrowserActivity.getLocationPermissions()` checks grants and launches the disclosure activity. Its activity-result handling calls `window.CHTCore.AndroidApi.v1.locationPermissionRequestResolved()`. `RequestCode.ACCESS_LOCATION_PERMISSION` identifies this flow. |
| JavaScript bridge | `MedicAndroidJavascript.getLocationPermissions()` exposes the permission flow to the hosted web app. |
| Browser geolocation | `EmbeddedBrowserActivity.setUpUiClient()` installs a `WebChromeClient` whose geolocation callback approved and remembered every requesting origin with `callback.invoke(origin, true, true)`. |
| Disclosure UI | `RequestLocationPermissionActivity.java`, `res/layout/request_location_permission.xml`, `location_pin.png` in four drawable density directories, and `locRequest*` strings in default and translated resources. |
| Existing tests | `RequestLocationPermissionActivityTest.java` and location-permission cases in `EmbeddedBrowserActivityTest.java` exercised the original grant/request behavior. |

## Implementation sequence

### 1. Disable WebView geolocation in future builds

- Explicitly call `WebSettings.setGeolocationEnabled(false)` during WebView configuration, before loading any page.
- Replace the unconditional approval callback with explicit denial: `callback.invoke(origin, false, false)`. Retain this as a defensive boundary and test it directly.
- Audit all WebView creation/configuration paths so none can re-enable location or install an approving callback.
- No cleanup of remembered grants or migration of existing installations is required.

Implementation status:

- The shared WebView is configured with geolocation disabled immediately after inflation, before the Fairvoice login overlay/coordinator or any navigation. Its geolocation prompt callback explicitly denies access without retaining the decision.
- Source audit found one WebView declaration (`src/main/res/layout/main.xml`), no programmatic WebView creation, and one WebChromeClient installation (`EmbeddedBrowserActivity`). URL handlers and Fairvoice login flows reuse that WebView; no production path re-enables geolocation or installs an approving callback.
- Regression tests in `EmbeddedBrowserActivityTest` check that geolocation is explicitly disabled before URL loading and that the prompt callback invokes `(origin, false, false)`.
- Verification: `make test flavor=Fairvoice` passed PMD and Checkstyle, then stopped at SpotBugs because Android SDK platform 36 and build tools 36.0.0 are missing and their licenses are unaccepted. The focused `testFairvoiceDebugUnitTest` run is blocked by the same SDK prerequisites. This checkout defines only the Fairvoice flavor, so the documented Unbranded test task is unavailable. Unit tests and device/browser verification remain pending in a configured Android environment.

### 2. Remove the native permission flow and declarations

- Delete `ACCESS_COARSE_LOCATION` and `ACCESS_FINE_LOCATION`, the location feature declarations and their explanatory comment, and the disclosure activity declaration from the main manifest.
- Delete `RequestLocationPermissionActivity.java`.
- Remove the permission-checking method in `EmbeddedBrowserActivity`, its location activity-result branch, `locationRequestResolved()`, and `RequestCode.ACCESS_LOCATION_PERMISSION`. Preserve explicit numeric values for unrelated request codes.
- Remove the JavaScript bridge location method outright; no compatibility stub is needed.
- Remove imports and helpers made unused by these changes; keep permission utilities still used by storage, SMS, or other features.
- Inspect flavor overlays and dependency manifest contributions. Verify that merged manifests contain no location permissions, including `ACCESS_BACKGROUND_LOCATION`, `ACCESS_MEDIA_LOCATION`, or location foreground-service declarations. If a dependency adds them, remove the unnecessary dependency or use targeted manifest removal and document why.
- Inspect dependencies for location APIs before changing them. The Google authentication dependencies in `build.gradle` are not evidence of a location SDK and should not be removed solely because they are Google libraries.

Implementation status:

- Removed the location permissions, hardware features, and disclosure activity from the main manifest; deleted the disclosure activity and its tests. Removed the native permission method, activity-result branch, resolution callback, request code 100, and JavaScript bridge method. Unrelated request codes retain their explicit values 101–105, and shared permission helpers remain available for other features.
- Replaced permission-grant tests with checks that the bridge method is absent and remaining request codes are stable. Step 1's WebView denial tests remain in place.
- Audited both source manifests (main and Fairvoice overlay), production Java location API references, and the resolved debug/release dependency graphs. Inspected all 55 AAR manifests in each runtime configuration: none declares location permissions, hardware features, or a location foreground service. No location SDK was found; authentication dependencies remain unchanged. No dependency manifest removal overrides were necessary.
- Added `make test-location-manifests`, also required by `make test`, to check every flavor/build type's merged manifest through AGP artifact providers. It rejects Android location permissions (including background, media, and foreground-service location), location hardware features, the deleted activity/aliases, and location foreground-service types.
- Verification: both Fairvoice debug and release merged manifests passed. Controlled fixtures confirmed rejection of forbidden declarations and acceptance of a clean manifest. PMD and Checkstyle passed. `make test flavor=Fairvoice` and `make assemble-all-debug` remain blocked by missing SDK platform 36/build tools 36.0.0 and unaccepted licenses. JVM tests, packaged APK manifest inspection, and device smoke tests remain pending in a configured Android environment. Location-only resources and capability documentation were subsequently removed or updated in step 3.

### 3. Remove location-only resources and documentation

- Delete `src/main/res/layout/request_location_permission.xml` and `location_pin.png` from `drawable-mdpi`, `drawable-hdpi`, `drawable-xhdpi`, and `drawable-xxhdpi`.
- Remove `locRequestTitle`, `locRequestMessage`, `locRequestOkButton`, `locRequestDenyButton`, and `locRequestIconDescription` from every `src/**/res/values*/strings.xml` that defines them. Delete resource files left empty only after checking for unrelated entries.
- Update the capability overview and JavaScript contract in `AGENTS.md`, plus any other documentation describing location access as supported.

Implementation status:

- Deleted the disclosure layout and all four density-specific location icons. Removed all 50 location disclosure strings from the default resources and nine translations. Deleted the Bambara (`bm`), Cebuano (`ceb`), and Hiligaynon (`hil`) string files after confirming that they contained no unrelated entries; retained unrelated translations in every other file. Removed the now-unused tools namespace from the Nepali strings file.
- Updated `AGENTS.md`'s capability overview and JavaScript contract, added an unreleased changelog entry, and updated both Markdown and HTML privacy-policy copies for upcoming versions. Terms for earlier installed versions and historical location data remain documented. Historical release notes remain unchanged. The original-implementation section above is retained as historical context.
- Verification: parsed all remaining resource XML and compared every non-location string entry against the pre-step-3 revision; all unrelated entries are preserved. A source search found no remaining location disclosure strings, layout, or icon references. Both debug and release merged-manifest checks passed, as did PMD and Checkstyle.
- `make test flavor=Fairvoice` and `make assemble-all-debug` are still blocked by missing SDK platform 36/build tools 36.0.0 and unaccepted licenses. JVM tests, APK/resource packaging and packaged-manifest inspection, emulator/browser checks, and device smoke tests remain pending. The repository policy copies are updated; no published policy or store declaration was changed.

## Verification

- Replace the old permission-grant tests in `EmbeddedBrowserActivityTest.java`; delete `RequestLocationPermissionActivityTest.java` with its removed activity.
- Add focused regression tests proving geolocation is disabled before navigation, the browser callback denies without persisting a grant, and no location bridge method remains exposed.
- Add a manifest regression check across flavors/build types for forbidden location permissions and features, and the removed activity. Inspect packaged APK manifests as well as source manifests so dependency contributions cannot escape detection.
- Run `make test` for unit tests and lint, then `make assemble-all-debug` to check resource/manifest merging across flavors. Run `make test-ui` and `make test-ui-gamma` in the configured emulator environment.
- Exercise a controlled page calling both `navigator.geolocation.getCurrentPosition` and `watchPosition`: neither may deliver coordinates or show a permission prompt. Confirm normal application use still works after denial; avoid relying on one exact browser error message.
- Test a fresh installation on the minimum supported Android version and a modern Android version. Verify location permissions are absent in system settings and normal survey use works without location collection.
- Smoke-test login, offline use/sync, file capture, SMS, MRDT, notifications, and external-app workflows affected by shared activity/result handling.
- Search production sources for location permissions, the deleted activity/resources, approval callbacks, and location API calls. Review intentional references rather than treating unrelated `window.location` navigation or filesystem paths as device location collection.

## Completion criteria

- Every shipped flavor's packaged manifest is free of location permissions, location hardware features, and the removed disclosure activity.
- No runtime path requests location access or grants WebView geolocation, in future builds.
- Location-only UI, the location bridge method, and its completion callback are removed.
- Verification covers future builds and fresh installs; existing installed versions and historical data require no migration or remediation.
- Required checks pass and the release notes describe the removed capability. Review published privacy disclosures and store declarations against the resulting behavior.
