# Fairvoice staging builds

Set up staging with its own Android application ID, Firebase project, CHT deployment, and Play Console app. Testers can then install staging alongside production.

| | Production | Staging |
| --- | --- | --- |
| Build variant | `fairvoiceRelease` | `fairvoiceStaging` |
| Application ID | `com.msgvox.mobile.fairvoice` | `com.msgvox.mobile.fairvoice.staging` |
| CHT and login routing | Production endpoints | Staging endpoints |
| Distribution | Fairvoice Play app | Fairvoice Staging Play app → Internal testing |

## 1. Add the staging build

The repo currently has the `fairvoice` flavor. In [build.gradle](build.gradle), add this after `release` inside `android.buildTypes`. It reuses the Fairvoice code, resources, and release settings.

```groovy
staging {
  initWith release
  applicationIdSuffix '.staging'
  matchingFallbacks = ['release']
}
```

Create `src/staging/res/values/strings.xml` with these overrides. Replace both example endpoints with your staging values. Make sure the routing file points to staging CHT and identity-provider services.

```xml
<resources>
  <string name="app_name">Fairvoice Staging</string>
  <string name="app_host">cht-staging.example.com</string>
  <string name="login_routing_url" translatable="false">https://login-staging.example.com/android/configuration.json</string>
</resources>
```

[Android build variants](https://developer.android.com/build/build-variants)

## 2. Set up Firebase

1. In the [Firebase console](https://console.firebase.google.com/), create a staging project and keep the existing production project for production. In each project's **Project settings → Your apps**, register the Android app with the exact application ID from the table. [Firebase Android setup](https://firebase.google.com/docs/android/setup)
2. Download each app's `google-services.json`. Put production in `src/fairvoice/google-services.json` and staging in `src/fairvoiceStaging/google-services.json`. Update any build jobs that supply these files so each uses the matching path. The repo ignores these files, so provide them separately on each build machine. [Google Services plugin](https://firebase.google.com/docs/android/google-services-plugin-and-file)
3. In the staging project's **Project settings → Cloud Messaging**, check that the **Firebase Cloud Messaging API (V1)** is enabled. In the associated Google Cloud project's **IAM**, grant the staging CHT runtime identity **Firebase Cloud Messaging API Admin**. Configure staging CHT with the staging project ID and Application Default Credentials. Keep the runtime credentials on the server. [FCM HTTP v1 setup](https://firebase.google.com/docs/cloud-messaging/send/v1-api)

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
