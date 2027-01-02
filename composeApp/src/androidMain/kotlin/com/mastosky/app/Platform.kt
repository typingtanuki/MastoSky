package com.mastosky.app

import android.content.Context
import android.content.Intent
import android.net.Uri

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.activity.compose.setContent
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom

private lateinit var appContext: Context
private val oauthCallbackState = MutableStateFlow<String?>(null)

fun initializePlatform(context: Context) {
    appContext = context.applicationContext
}

private fun securePreferences() = EncryptedSharedPreferences.create(
    appContext,
    "mastosky-secure-v1",
    MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
)

actual fun platformReadSecureValue(key: String): String? = securePreferences().getString(key, null)

actual fun platformWriteSecureValue(key: String, value: String) {
    securePreferences().edit().putString(key, value).apply()
}

actual fun createSocialHttpClient(): HttpClient = HttpClient(Android) {
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 30_000
    }
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
}

actual fun createOAuthState(): String = secureRandomToken(32)
actual fun createOAuthVerifier(): String = secureRandomToken(48)
actual fun createOAuthChallenge(verifier: String): String =
    MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)).toBase64UrlNoPadding()

private fun secureRandomToken(size: Int): String {
    val bytes = ByteArray(size)
    SecureRandom().nextBytes(bytes)
    return bytes.toBase64UrlNoPadding()
}

actual val oauthCallback: StateFlow<String?> = oauthCallbackState

actual fun updateOAuthCallback(uri: String?) {
    oauthCallbackState.value = uri
}

actual fun launchAuthorizationUrl(url: String) {
    appContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        initializePlatform(this)
        intent.dataString?.takeIf { Uri.parse(it).scheme == "mastosky" }?.let(::updateOAuthCallback)
        setContent { App() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.dataString?.takeIf { Uri.parse(it).scheme == "mastosky" }?.let(::updateOAuthCallback)
    }
}

@Composable
actual fun InlineMediaPlayer(media: TimelineMedia) {
    val context = LocalContext.current
    val player = androidx.compose.runtime.remember(media.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(media.url))
            playWhenReady = false
            prepare()
        }
    }
    androidx.compose.runtime.DisposableEffect(player) {
        onDispose { player.release() }
    }
    AndroidView(
        factory = { viewContext ->
            PlayerView(viewContext).apply {
                this.player = player
                useController = true
            }
        },
        update = { it.player = player },
        modifier = Modifier.fillMaxWidth().height(if (media.kind == TimelineMediaKind.AUDIO) 76.dp else 240.dp),
    )
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}
