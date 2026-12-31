# MastoSky

Android-first Kotlin Multiplatform client for one newest-first timeline across multiple Mastodon and Bluesky accounts. The UI follows the phone's system light/dark appearance. Posts repeated across accounts are grouped by canonical status URI/URL, and replies are excluded from the main feed. Images render inline; tapping a post opens its provider thread/comments. Posts become read when they enter the visible viewport, with per-account post ID and timestamp checkpoints used to resume at the next older unread item.

## Build

Requires JDK 11+ and Android SDK Platform 35. With Gradle installed:

```sh
gradle :composeApp:testDebugUnitTest :composeApp:assembleDebug
```

The KMP module also declares iOS framework targets. Android builds use the Android Ktor engine; iOS uses Darwin. An iOS host app must register the `mastosky` URL scheme and forward `mastosky://oauth` callbacks to `receiveOAuthCallbackFromHost`.

## Connect and manage accounts

Open **Settings** using the gear icon. Pull down from the top of the timeline to refresh.

- **Mastodon:** enter an HTTPS instance domain. MastoSky registers a read-only OAuth client, opens the instance authorization page in the system browser, and uses state validation plus PKCE through the `mastosky://oauth` callback. **Check login** verifies the saved token; Mastodon access tokens do not use a standard refresh-token flow. Use **Add account** again to reauthorize an existing account; its stored credentials are replaced.
- **Bluesky:** enter a handle and app password. MastoSky creates a session, persists its access/refresh tokens, refreshes expired access tokens automatically during sync, and offers **Renew login** for explicit renewal. If the refresh token expires, add the account again with a new app password to replace its session.
- **Remove:** asks for confirmation, attempts provider-side revocation/logout, then removes the local session and read checkpoint. If provider logout fails, local removal still completes and the error is shown.

Android stores account tokens, OAuth-in-progress state, and read markers in AndroidX EncryptedSharedPreferences backed by Android Keystore. iOS stores them in Keychain.
