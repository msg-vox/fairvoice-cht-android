# Fairvoice staging builds

Set up staging with its own Android application ID, Firebase project, CHT deployment, and Play Console app. Testers can then install staging alongside production.

| | Production | Staging |
| --- | --- | --- |
| Build variant | `fairvoiceRelease` | `fairvoiceStaging` |
| Application ID | `com.msgvox.mobile.fairvoice` | `com.msgvox.mobile.fairvoice.staging` |
| CHT and login routing | Production endpoints | Staging endpoints |
| Distribution | Fairvoice Play app | Fairvoice Staging Play app → Internal testing |

## 1. Add the staging build

The `fairvoice` flavor and `staging` build type are already defined in [build.gradle](build.gradle). The staging build reuses the Fairvoice code, resources, and release settings.

```groovy
staging {
  initWith release
  applicationIdSuffix '.staging'
  matchingFallbacks = ['release']
}
```

Check `src/staging/res/values/strings.xml` for these overrides. The example below shows where the staging endpoints go. Make sure the routing file points to staging CHT and identity-provider services.

```xml
<resources>
  <string name="app_name">Fairvoice Staging</string>
  <string name="app_host">cht-staging.example.com</string>
  <string name="login_routing_url" translatable="false">https://login-staging.example.com/android/configuration.json</string>
</resources>
```

[Android build variants](https://developer.android.com/build/build-variants)

## 2. Set up Firebase

### 2.1 Create the staging project and register the Android app

1. Open the [Firebase console](https://console.firebase.google.com/) and create a project for **Fairvoice Staging**. Keep using the existing Firebase project for production. Google Analytics is optional for this setup.
2. In the staging project, open **Project settings → General**. Copy the **Project ID** for the staging CHT configuration.
3. Under **Your apps**, choose **Add app → Android**. Enter `com.msgvox.mobile.fairvoice.staging` in **Android package name**, then select **Register app**. The app nickname is optional. You can leave the SHA-1 field blank for Cloud Messaging.
4. Select **Download google-services.json**. To download it again later, select the registered Android app under **Project settings → General → Your apps**. For production, download the file from the existing project's Android app registered as `com.msgvox.mobile.fairvoice`.

The repository already applies the Google Services Gradle plugin and includes the Firebase Messaging SDK. [Firebase Android setup](https://firebase.google.com/docs/android/setup)

### 2.2 Put each Firebase configuration in its Gradle directory

Use these paths relative to the repository root, alongside the root `build.gradle`:

| Build variant | Firebase project | File path |
| --- | --- | --- |
| `fairvoiceStaging` | Staging | `src/fairvoiceStaging/google-services.json` |
| `fairvoiceRelease` | Production | `src/fairvoice/release/google-services.json` |

In Android Studio, open the **Project** tool window and select **Project** from its view dropdown. Right-click `src`, choose **New → Directory**, and enter `fairvoiceStaging` if the folder is missing. Copy the staging download directly into that folder. For production, create `release` under `src/fairvoice` and copy the production download there. The staging strings in `src/staging/res/values/strings.xml` belong to the build type. The staging JSON belongs to the combined flavor and build type. [Android Studio source sets](https://developer.android.com/build/build-variants#sourcesets)

If you already have production JSON at `src/fairvoice/google-services.json`, move it to `src/fairvoice/release/google-services.json`. The Google Services plugin checks that flavor-wide path before `src/fairvoiceStaging/`, so leaving a copy there can make staging pick up the production file. If you also build `fairvoiceDebug`, supply its Firebase config at `src/fairvoice/debug/google-services.json`. The repository ignores these JSON files. Update any CI jobs that supply them to use the same paths. [Google Services config files](https://firebase.google.com/docs/android/google-services-plugin-and-file)

### 2.3 Verify the Android configuration

From the repository root, run the staging check. Run the release check as well if you have the production file locally.

```sh
./gradlew processFairvoiceStagingGoogleServices --rerun-tasks --info
./gradlew processFairvoiceReleaseGoogleServices --rerun-tasks --info
```

Check that each task succeeds and that its `Parsing json file` line shows the path in the table. If Gradle reports **No matching client found for package name**, check the path Gradle selected and confirm the JSON contains a client with the variant's exact application ID. Check `project_info.project_id` in each download to confirm it came from the intended Firebase project. [Google Services plugin troubleshooting](https://firebase.google.com/docs/android/google-services-plugin-and-file)

### 2.4 Connect staging CHT to Firebase Cloud Messaging

1. In the staging Firebase project, open **Project settings → Cloud Messaging** and confirm **Firebase Cloud Messaging API (V1)** is enabled. If needed, enable it for the staging project in Google Cloud Console.
2. In the staging Google Cloud project's **IAM** page, grant **Firebase Cloud Messaging API Admin** to the service account used by the staging CHT runtime.
3. Configure staging CHT to send FCM messages to the staging **Project ID** from step 2.1 and to authenticate with Application Default Credentials for that service account. Keep the runtime credentials on the server. The Android JSON config connects the app to Firebase, and the server credentials authorize CHT to send messages.
4. Complete the emulator notification test in step 4 to verify delivery from staging CHT to the installed app.

[FCM HTTP v1 setup](https://firebase.google.com/docs/cloud-messaging/send/v1-api)

## 3. Publish to Play internal testing

1. Create **Fairvoice Staging** as a separate app in Play Console and set up Play App Signing. Export the staging upload key settings as `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. [Play App Signing](https://developer.android.com/studio/publish/app-signing)
2. Build the signed bundle. Increase the final number for each staging upload and use a value higher than any version code already uploaded to the staging app.

   ```sh
   RELEASE_VERSION=v1.0.0-fv-1 ./gradlew bundleFairvoiceStaging
   ```

3. In **Fairvoice Staging → Test and release → Testing → Internal testing**, create a release, upload the `.aab` from `build/outputs/bundle/fairvoiceStaging/`, and roll it out. In **Testers**, add the testers' Google accounts, save, and share the opt-in link. Testers open the link with an approved account and install from Google Play. [Play internal testing](https://support.google.com/googleplay/android-developer/answer/9845334)

## 4. Test in the Android Studio emulator

1. In Android Studio's **Device Manager**, create and start a virtual device with a **Google Play** system image. [Create a virtual device](https://developer.android.com/studio/run/managing-avds)
2. To test the Play release, sign in to Google Play on the emulator with an approved account, open the opt-in link, and install it. To test a local build, use the staging signing settings from step 3 and run `./gradlew installFairvoiceStaging` with the emulator running. Use separate virtual devices for Play and local installs if their signing certificates differ. [Run an Android build](https://developer.android.com/studio/run/index.html)
3. Open **Fairvoice Staging**, sign in with a staging account, and allow notifications. From a second staging account, send a CHT message while the app is in the background. Tap the notification and confirm it opens the correct conversation. This checks the full staging CHT-to-Firebase delivery path.
