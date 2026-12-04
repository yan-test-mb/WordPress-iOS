# WordPress for Android (preview)

This preview lets you connect to self-hosted sites, sign in to WordPress.com when configured, and list, read, draft, edit, and publish posts. **Try demo** works without an account; demo posts stay on your device.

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

The WordPress REST API must be enabled. XML-RPC-only sites aren't supported.

The last self-hosted connection is encrypted at rest using Android Keystore and restored when the app relaunches. Other self-hosted connections are kept for the current session. **Disconnect site** in **Me** removes that connection from this device; it does not revoke the application password on the site.

The editor accepts plain text or raw HTML so it can preserve the markup in existing posts; it is not a block editor. New posts default to drafts. Publishing is a separate confirmed action; updates to already-published posts go live when saved.

Choose **Switch site** in My Site to find both self-hosted and WordPress.com sites or add another connection. **Site settings** lets eligible self-hosted users change the site title and tagline. **Me** gives access to self-hosted account settings and app appearance.

### Test a custom post type

On a test site that already has the **Books** type, connect with an account that can edit and publish books. Open **Books** from **My Site** alongside **Posts** and check **All**, **Published**, **Drafts**, **Scheduled**, and **Trash**. From **Drafts**, use **Add new** and **Save draft**; the editor should stay open and show **Draft saved.** Leave the editor, reopen the book, and publish it. The app should return to **Drafts**; the book should now appear under **Published** in Books without appearing in the regular Posts list. In iOS, open **Books** from the same site's menu to compare.

If you don't have a seeded test site, put the following in a must-use plugin (e.g. `wp-content/mu-plugins/parity-books.php`) on your own test WordPress instance:

```php
<?php
add_action( 'init', function () {
    register_post_type( 'book', array(
        'labels'       => array( 'name' => 'Books', 'singular_name' => 'Book' ),
        'public'       => true,
        'show_in_rest' => true,
        'rest_base'    => 'books',
        'supports'     => array( 'title', 'editor', 'author' ),
    ) );
} );
```

Seed a draft and a published book in WP Admin under **Books → Add New**, or run `wp post create --post_type=book --post_title='Draft book' --post_status=draft` and `wp post create --post_type=book --post_title='Published book' --post_status=publish` from that instance. The Android Compose test uses an in-process REST fixture and does not need a running WordPress site or real credentials.

To try the **Author filter**, enable `author` support on existing Books registrations and assign books to two different accounts. **Mine** shows books assigned to the signed-in account in the selected status tab. **Search** looks across non-trashed statuses while respecting the selected author filter; **Cancel** returns to the selected tab and author.

## Sign in to WordPress.com

1. Create a WordPress.com OAuth application for this Android preview in the [developer dashboard](https://developer.wordpress.com/apps/). Register `https://<callback-host>/oauth2-callback` exactly as its redirect URL, using an HTTPS domain you control.
2. Set `WPCOM_CLIENT_ID`, `WPCOM_CLIENT_SECRET`, and `WPCOM_CALLBACK_HOST` (lowercase host only) through the build environment or your user's untracked `~/.gradle/gradle.properties`. Without all three, the app disables WordPress.com sign-in and still supports self-hosted sites and demo mode.
3. On the callback host, publish [Digital Asset Links](https://developer.android.com/training/app-links/configure-assetlinks) at `/.well-known/assetlinks.json` for `org.wordpress.android.port` and the signing certificate of the APK you install. Confirm that the device has verified the domain before testing. Do not log or forward callback query parameters at the host.
4. Choose **Sign in to WordPress.com**, authorize in the browser, then select a site from **My Sites**. The access token is encrypted at rest using Android Keystore. **Sign out of WordPress.com** in **Me** removes the app's local token and WordPress.com sites without disconnecting self-hosted sites. It does not clear browser cookies or revoke the grant on WordPress.com.

The WordPress.com token endpoint requires a client secret and does not support PKCE. The configured client secret is embedded in the APK and can be extracted. Use a dedicated preview client; do not distribute a configured APK as a production app without moving the exchange behind a server.

See [PORTING.md](PORTING.md) for follow-on work.
