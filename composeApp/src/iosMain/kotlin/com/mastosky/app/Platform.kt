package com.mastosky.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitViewController
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFTypeRefVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import platform.AVFoundation.AVPlayer
import platform.AVKit.AVPlayerViewController
import platform.CommonCrypto.CC_SHA256
import platform.CoreFoundation.CFDictionary
import platform.Foundation.NSData
import platform.Foundation.NSMutableDictionary
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.NSURL
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.UIKit.UIApplication

private const val KEYCHAIN_SERVICE = "com.mastosky.app"
private val oauthCallbackState = MutableStateFlow<String?>(null)

actual fun platformReadSecureValue(key: String): String? = memScoped {
    val query = keychainQuery(key).apply {
        setObject(true, forKey = kSecReturnData)
        setObject(kSecMatchLimitOne, forKey = kSecMatchLimit)
    }
    val result = alloc<CFTypeRefVar>()
    if (SecItemCopyMatching(query as CFDictionary, result.ptr) != errSecSuccess) return@memScoped null
    val data = result.value as? NSData ?: return@memScoped null
    val bytes = data.bytes?.reinterpret<ByteVar>()?.readBytes(data.length.toInt()) ?: return@memScoped null
    bytes.decodeToString()
}

actual fun platformWriteSecureValue(key: String, value: String) {
    val bytes = value.encodeToByteArray()
    val data = bytes.usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong()) }
    val query = keychainQuery(key)
    val attributes = NSMutableDictionary().apply { setObject(data, forKey = kSecValueData) }
    val status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
    when (status) {
        errSecSuccess -> Unit
        errSecItemNotFound -> check(SecItemAdd(query.apply { setObject(data, forKey = kSecValueData) } as CFDictionary, null) == errSecSuccess) {
            "Could not store credentials in the iOS Keychain."
        }
        else -> error("Could not update credentials in the iOS Keychain.")
    }
}

actual fun createSocialHttpClient(): HttpClient = HttpClient(Darwin) {
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 30_000
    }
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
}

actual fun createOAuthState(): String = NSUUID().UUIDString
actual fun createOAuthVerifier(): String = NSUUID().UUIDString + NSUUID().UUIDString

actual fun createOAuthChallenge(verifier: String): String {
    val bytes = verifier.encodeToByteArray()
    val digest = ByteArray(32)
    bytes.usePinned { input ->
        digest.usePinned { output ->
            CC_SHA256(input.addressOf(0), bytes.size.toUInt(), output.addressOf(0).reinterpret())
        }
    }
    return digest.toBase64UrlNoPadding()
}

actual val oauthCallback: StateFlow<String?> = oauthCallbackState

actual fun updateOAuthCallback(uri: String?) {
    oauthCallbackState.value = uri
}

actual fun launchAuthorizationUrl(url: String) {
    NSURL(string = url)?.let { UIApplication.sharedApplication.openURL(it) }
}

/** The containing iOS app should forward its `mastosky://oauth` URL here. */
fun receiveOAuthCallbackFromHost(uri: String) {
    updateOAuthCallback(uri)
}

private fun keychainQuery(key: String) = NSMutableDictionary().apply {
    setObject(kSecClassGenericPassword, forKey = kSecClass)
    setObject(KEYCHAIN_SERVICE, forKey = kSecAttrService)
    setObject(key, forKey = kSecAttrAccount)
}

@Composable
actual fun InlineMediaPlayer(media: TimelineMedia) {
    val player = remember(media.url) {
        AVPlayer(uRL = NSURL(string = media.url)!!)
    }
    DisposableEffect(player) {
        onDispose { player.pause() }
    }
    UIKitViewController(
        factory = {
            AVPlayerViewController().apply {
                this.player = player
                showsPlaybackControls = true
            }
        },
        modifier = Modifier.fillMaxWidth().height(if (media.kind == TimelineMediaKind.AUDIO) 76.dp else 240.dp),
    )
}

@Suppress("UNUSED_PARAMETER")
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit
