# MastoSky

MastoSky is a read-only, multi-social-network client for Mastodon and Bluesky. It deliberately has no posting, replying, liking, or other social-interaction features. The timeline contains only posts from accounts you follow and posts they have reposted or boosted—no discovery feed or unrelated content.

The wellness goal is a calmer, finite way to catch up and reach Inbox Zero. Posts appear in one oldest-to-newest timeline; a post becomes read only after its images finish loading and it scrolls fully off-screen. Read post IDs and timestamps are retained for 45 days, and read or older-than-45-day posts are hidden. The UI follows the phone's system light/dark appearance. Posts repeated across accounts are grouped by canonical status URI/URL, and replies are excluded from both timelines. Images render inline, URLs are clickable, and tapping a post opens a full-screen thread view with image alt text. Each account has a distinct timeline border and account-card color.

## Build

Requires JDK 21 and Android SDK Platform 35. Use the checked-in Gradle 8.14.3 wrapper:

```sh
./gradlew :composeApp:testDebugUnitTest :composeApp:assembleDebug
```

The KMP module also declares iOS framework targets. Android builds use the Android Ktor engine; iOS uses Darwin. An iOS host app must register the `mastosky` URL scheme and forward `mastosky://oauth` callbacks to `receiveOAuthCallbackFromHost`.

## Build a debug APK

The versioned Metafac factory lives in `.metafac/apk-factory/`. With Rust 1.85+, JDK 21, and Android SDK Platform 35 installed, run from the repository root:

```sh
cargo run --locked --manifest-path .metafac/apk-factory/Cargo.toml
```

It runs the fixed Android unit-test task, assembles the debug APK, then verifies the APK file exists and is non-empty. The output is `composeApp/build/outputs/apk/debug/composeApp-debug.apk`. No arbitrary Gradle task arguments are accepted. Build logs are retained by Metafac and referenced on failure.

The GitHub Actions **Build debug APK** workflow runs only when manually dispatched. On success it uploads the debug APK as a seven-day artifact. It does not sign a release APK or install to a device.

## Connect and manage accounts

Open **Settings** using the gear icon. Pull down from the top of the timeline to refresh.

- **Mastodon:** enter an HTTPS instance domain. MastoSky registers a read-only OAuth client, opens the instance authorization page in the system browser, and uses state validation plus PKCE through the `mastosky://oauth` callback. **Check login** verifies the saved token; Mastodon access tokens do not use a standard refresh-token flow. Use **Add account** again to reauthorize an existing account; its stored credentials are replaced.
- **Bluesky:** enter a handle and app password. MastoSky creates a session, persists its access/refresh tokens, refreshes expired access tokens automatically during sync, and offers **Renew login** for explicit renewal. If the refresh token expires, add the account again with a new app password to replace its session.
- **Remove:** asks for confirmation, attempts provider-side revocation/logout, then removes the local session and its saved read history. If provider logout fails, local removal still completes and the error is shown.

Android stores account tokens, OAuth-in-progress state, and read history in AndroidX EncryptedSharedPreferences backed by Android Keystore. iOS stores them in Keychain.
