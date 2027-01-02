# MastoSky

Social media with a finish line.

<img src="assets/mastosky-logo.png" alt="MastoSky logo of blue and violet streams converging" width="180">

MastoSky is a read-only client for Mastodon and Bluesky. It brings posts from the providers' home and following timelines into one oldest-first inbox, so you can catch up and stop. It does not provide a separate discovery feed or controls to publish, reply, like, or repost.

## Features

- One chronological timeline for multiple Mastodon and Bluesky accounts.
- Replies are excluded from the main timeline.
- Posts are marked read after their images finish loading or fail and the post scrolls fully off-screen.
- Read posts are hidden, so the inbox can become empty.
- Matching Mastodon status URLs or Bluesky AT Protocol URIs returned by multiple accounts are grouped. Matching is provider-specific and depends on the canonical identifier returned by the provider.
- Account-colored cards, inline images, clickable link labels, and a full-screen post details view with comments and image alt text.
- Tap-to-reveal content warnings and inline audio/video players that never autoplay.
- Repost markers with a setting to hide reposts, plus per-post bookmarks collected newest-saved first.
- Settings to hide hashtags and images or require confirmation before opening links.
- Light and dark appearance follows the phone's system setting.

## How it works

1. On sync, MastoSky requests one page of up to 40 items from each connected account's provider timeline.
2. It combines fetched posts, excludes replies and posts older than 45 days, and shows unread posts oldest first.
3. As you scroll, a post is marked read only after it has fully left the screen and its image requests have settled. When images are hidden, image loading does not block read tracking. A grouped post marks each account source as read.
4. Read posts disappear from the timeline. If more provider pages are available within the 45-day window, use **Load older posts** at the top to fetch up to three more pages per account. Pull up from the bottom of the timeline to refresh. At the end of the loaded feed, a full-height **You are all caught up** screen marks the stopping point.

The timeline only contains posts returned by pages it has fetched. **Inbox 0** means no unread posts remain in the available recent pages; it is not a promise that every post the provider has ever stored was fetched. Read markers are pruned when their timeline event is older than 45 days.

## Installation

There is no public APK release listed for this repository. Android users can build the app from source using the instructions below. If you have permission to run GitHub Actions for the repository, you can manually dispatch the [Build debug APK workflow](.github/workflows/build-apk.yml) and download its artifact. The artifact expires after seven days and is a debug build, not a production release.

## Getting started

1. Open **Settings** with the gear icon, then choose **Add account**.
2. Choose **Mastodon** or **Bluesky** in the **Connect account** dialog.
3. For Mastodon, enter your HTTPS instance domain and select **Continue to sign in**. Approve access in the browser; MastoSky returns to the timeline after sign-in.
4. For Bluesky, enter your handle and an app password, then select **Connect**. Create an app password in [Bluesky settings](https://bsky.app/settings/app-passwords); do not enter your main account password.
5. Return to the timeline. Pull up from the bottom to refresh.

Use the bookmark button beside Settings to browse saved posts, newest saved first. Settings also include controls for reposts, hashtags, images, and link-opening confirmation. **Check login** verifies a Mastodon account, **Renew login** renews a Bluesky session, and **Remove account** removes an account from this device.

## Platform support

| Platform | Current support |
| --- | --- |
| Android | Android 7.0 (API 24) or later. The app targets Android API 35. No public APK release is currently listed. |
| iOS | The project builds Kotlin Multiplatform framework targets, but this repository does not contain an installable iOS host app or public iOS distribution. |

## Intentional limitations

MastoSky is for reading, not interacting. It has no compose, reply, like, repost, or discovery controls. Replies can still be read in the post details view, which loads the provider's conversation or thread.

MastoSky requests Mastodon's home timeline and Bluesky's following timeline rather than a discovery feed. Reposts from both providers are shown by default and can be hidden in Settings. The timeline depends on the pages and history the providers return; it does not guarantee a complete archive.

## Privacy and authentication

MastoSky sends API requests to the Mastodon instance you enter and to Bluesky's `bsky.social` XRPC endpoint. Post images and audio/video media are loaded from HTTPS URLs supplied by the posts; players remain paused until the user starts playback. The app sources and declared direct dependencies contain no analytics or telemetry integration.

- **Mastodon:** MastoSky registers an OAuth client at the selected instance and requests the `read` scope. Sign-in opens the instance in the system browser and uses state validation and PKCE with the `mastosky://oauth` callback. **Check login** verifies the saved token; Mastodon access tokens do not use a standard refresh-token flow. To reauthorize, use **Add account** again.
- **Bluesky:** The app password is used to create a Bluesky session. MastoSky stores the returned access and refresh tokens, renews an expired access token during timeline fetch, and retries that fetch. **Renew login** requests a session renewal manually. The read-only interface does not make the Bluesky session a provider-enforced read-only token.
- **Local data:** Android stores account details, tokens, pending OAuth state, read history, preferences, and bookmarks in AndroidX EncryptedSharedPreferences backed by Android Keystore; Android backup is disabled. iOS uses Keychain. Read history is stored per account and post. Removing an account deletes its local credentials and read history even if provider sign-out fails; MastoSky reports that failure.

## Development

### Prerequisites and stack

For Android builds, use JDK 21 and Android SDK Platform 35 with the checked-in Gradle 8.14.3 wrapper. The app uses Kotlin Multiplatform, Compose Multiplatform, Ktor, and Coil. The Android minimum SDK is API 24. Rust 1.85 or later is only needed for the Metafac APK factory.

### Build, test, and install

Run unit tests and assemble the debug APK:

```sh
./gradlew :composeApp:testDebugUnitTest :composeApp:assembleDebug
```

To install the debug APK on a connected Android device or emulator:

```sh
./gradlew :composeApp:installDebug
```

The APK is written to `composeApp/build/outputs/apk/debug/composeApp-debug.apk`. It is a debug build, not a signed production release.

### Metafac APK factory

From the repository root, the factory's locked tests and build command are:

```sh
cargo test --locked --manifest-path .metafac/apk-factory/Cargo.toml
cargo run --locked --manifest-path .metafac/apk-factory/Cargo.toml
```

The factory runs the Android unit-test task, assembles the debug APK, and verifies that the expected APK is a non-empty file. It invokes fixed Gradle tasks with a 20-minute limit per task. Failures report bounded log output and a full-log path when available; the factory does not accept arbitrary Gradle task arguments.

### GitHub Actions

The **Build debug APK** workflow is manually dispatched. It tests the factory, runs the factory build, and uploads the APK as an artifact for seven days. It does not publish a GitHub Release or produce a production APK.

### iOS host integration

The KMP module declares iOS framework targets but does not include an iOS app. A host app must register the `mastosky` URL scheme and forward `mastosky://oauth` callbacks to `receiveOAuthCallbackFromHost` in order to complete Mastodon sign-in.

## License

MastoSky is licensed under the [MIT License](LICENSE).
