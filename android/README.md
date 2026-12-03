# WordPress for Android (preview)

This preview lets you connect to self-hosted WordPress sites and list, read, draft, edit, and publish posts. **Try demo** works without an account; demo posts stay on your device.

## Install

Download the `wordpress-android-debug` artifact from a successful **Android** workflow run, unzip it, and install the APK on a device or emulator running Android 8.0 or newer:

```sh
adb install -r app-debug.apk
```

## Build locally

Use JDK 17 and an Android SDK with Android 35, Build Tools 35.0.0, and Platform Tools. Set `ANDROID_HOME` to the SDK location or open this directory in Android Studio.

```sh
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Connect a real site

Use an HTTPS self-hosted WordPress site that supports application passwords (WordPress 5.6 or newer). In its dashboard, open **Users → Profile → Application Passwords** and generate one for this app. Enter the site's HTTPS address, your username, and the generated application password, not your regular login password. Use the final site address after any redirect. The app supports the usual `/wp-json/` root and the plain-permalink `?rest_route=/` fallback. Your WordPress role controls what you can edit or publish.

Use **Switch site** in My Site to see connected sites or add another. **Site settings** lets users with the appropriate WordPress permission change the site title and tagline. **Me** shows settings for the selected site's account and lets you disconnect it or change the app's appearance.

Credentials are kept only for the current app session. The editor accepts plain text or raw HTML so it can preserve the markup in existing posts; it is not a block editor. New posts default to drafts. Publishing is a separate confirmed action; updates to already-published posts go live when saved.

WordPress.com sign-in and Jetpack features aren't included yet. See [PORTING.md](PORTING.md) for follow-on work.
