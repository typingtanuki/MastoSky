package com.mastosky.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant

private val LightPalette = lightColorScheme(
    primary = Color(0xFF147A69),
    onPrimary = Color.White,
    secondary = Color(0xFF52636A),
    background = Color(0xFFF5F3EE),
    surface = Color.White,
    onSurface = Color(0xFF172B38),
    onSurfaceVariant = Color(0xFF52636A),
)

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF78D5C1),
    onPrimary = Color(0xFF00382F),
    secondary = Color(0xFFB3CBC3),
    background = Color(0xFF101815),
    surface = Color(0xFF1B2521),
    onSurface = Color(0xFFE2EAE6),
    onSurfaceVariant = Color(0xFFB6C7C0),
)

private enum class AppScreen { TIMELINE, SETTINGS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val controller = remember { FeedController() }
    val state by controller.state.collectAsState()
    val callbackUri by oauthCallback.collectAsState()
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(AppScreen.TIMELINE) }
    var showAddAccount by remember { mutableStateOf(false) }
    var accountToRemove by remember { mutableStateOf<SocialAccount?>(null) }
    var selectedPost by remember { mutableStateOf<TimelinePost?>(null) }
    val timeline = state.timeline
    val listState = rememberLazyListState()
    val colorScheme = if (isSystemInDarkTheme()) DarkPalette else LightPalette
    val markedVisibleKeys = remember { mutableSetOf<String>() }
    var positionedAtResume by remember { mutableStateOf(false) }

    LaunchedEffect(controller) { controller.refresh() }
    LaunchedEffect(callbackUri) {
        callbackUri?.let {
            controller.completeMastodonLogin(it)
            updateOAuthCallback(null)
        }
    }
    LaunchedEffect(listState, state.posts, screen) {
        if (screen != AppScreen.TIMELINE) return@LaunchedEffect
        if (state.posts.isNotEmpty() && !positionedAtResume) {
            timeline.resumeIndex()?.let { listState.scrollToItem(it) }
            positionedAtResume = true
        }
        if (state.posts.isEmpty()) return@LaunchedEffect
        val currentPosts = timeline.posts.associateBy(::postKey)
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .collect { visibleKeys ->
                visibleKeys.mapNotNull(currentPosts::get).forEach { post ->
                    val newSources = post.sources.filter { source ->
                        markedVisibleKeys.add("${source.accountId}:${source.postId}")
                    }
                    if (newSources.isNotEmpty()) controller.markRead(post, newSources)
                }
            }
    }

    MaterialTheme(colorScheme = colorScheme) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row {
                        if (screen == AppScreen.SETTINGS) {
                            IconButton(onClick = { screen = AppScreen.TIMELINE }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to timeline")
                            }
                        }
                        Column(Modifier.padding(top = 6.dp)) {
                            Text(if (screen == AppScreen.TIMELINE) "MastoSky" else "Settings", style = MaterialTheme.typography.headlineMedium)
                            if (screen == AppScreen.TIMELINE) {
                                Text("One timeline · newest first", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (screen == AppScreen.TIMELINE) {
                        IconButton(onClick = { screen = AppScreen.SETTINGS }) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                        }
                    } else {
                        Button(onClick = { showAddAccount = true }, enabled = !state.loading) { Text("Add account") }
                    }
                }
                state.error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                when (screen) {
                    AppScreen.TIMELINE -> PullToRefreshBox(
                        isRefreshing = state.loading,
                        onRefresh = { scope.launch { controller.refresh() } },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (timeline.posts.isEmpty()) {
                                item("empty") {
                                    Text(
                                        if (state.loading) "Syncing accounts…" else "Add an account in Settings to load your timeline.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 16.dp),
                                    )
                                }
                            }
                            itemsIndexed(timeline.posts, key = { _, post -> postKey(post) }) { index, post ->
                                Column {
                                    if (index == timeline.resumeIndex()) {
                                        Text(
                                            "CONTINUE READING · OLDEST UNREAD",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(bottom = 6.dp),
                                        )
                                    }
                                    PostCard(
                                        post = post,
                                        isRead = post.sources.all { state.markers[it.accountId] == ReadMarker(it.postId, it.createdAtEpochMillis) },
                                        onClick = { selectedPost = post },
                                    )
                                }
                            }
                        }
                    }
                    AppScreen.SETTINGS -> {
                        if (state.accounts.isEmpty()) {
                            Text("No accounts connected. Add a Mastodon or Bluesky account to get started.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(state.accounts, key = { it.id }) { account ->
                                    AccountSettingsCard(
                                        account = account,
                                        enabled = !state.loading,
                                        onRenew = { scope.launch { controller.renewAccount(account) } },
                                        onRemove = { accountToRemove = account },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddAccount) {
        AddAccountDialog(
            loading = state.loading,
            onDismiss = { showAddAccount = false },
            onStartMastodon = { instance ->
                showAddAccount = false
                scope.launch { controller.beginMastodonLogin(instance)?.let(::launchAuthorizationUrl) }
            },
            onConnectBluesky = { handle, password ->
                showAddAccount = false
                scope.launch { controller.addBluesky(handle, password) }
            },
        )
    }
    accountToRemove?.let { account ->
        AlertDialog(
            onDismissRequest = { if (!state.loading) accountToRemove = null },
            title = { Text("Remove ${account.handle}?") },
            text = { Text("MastoSky will try to sign out at the provider, then remove this session and its read position from this device.") },
            confirmButton = {
                TextButton(
                    enabled = !state.loading,
                    onClick = {
                        scope.launch {
                            controller.removeAccount(account)
                            accountToRemove = null
                        }
                    },
                ) { Text(if (state.loading) "Signing out…" else "Remove") }
            },
            dismissButton = { TextButton(enabled = !state.loading, onClick = { accountToRemove = null }) { Text("Cancel") } },
        )
    }
    selectedPost?.let { post ->
        PostThreadDialog(post, controller) { selectedPost = null }
    }
}

@Composable
private fun AccountSettingsCard(
    account: SocialAccount,
    enabled: Boolean,
    onRenew: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(if (account.service == SocialService.MASTODON) "Mastodon" else "Bluesky", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(3.dp))
            Text(account.handle, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = enabled, onClick = onRenew) {
                    Text(if (account.service == SocialService.BLUESKY) "Renew login" else "Check login")
                }
                TextButton(enabled = enabled, onClick = onRemove) { Text("Remove account") }
            }
        }
    }
}

@Composable
private fun AddAccountDialog(
    loading: Boolean,
    onDismiss: () -> Unit,
    onStartMastodon: (String) -> Unit,
    onConnectBluesky: (String, String) -> Unit,
) {
    var service by remember { mutableStateOf(SocialService.MASTODON) }
    var identity by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (service == SocialService.MASTODON) Button(onClick = { service = SocialService.MASTODON }) { Text("Mastodon") }
                    else OutlinedButton(onClick = { service = SocialService.MASTODON }) { Text("Mastodon") }
                    if (service == SocialService.BLUESKY) Button(onClick = { service = SocialService.BLUESKY }) { Text("Bluesky") }
                    else OutlinedButton(onClick = { service = SocialService.BLUESKY }) { Text("Bluesky") }
                }
                OutlinedTextField(
                    value = identity,
                    onValueChange = { identity = it },
                    label = { Text(if (service == SocialService.MASTODON) "Mastodon instance" else "Bluesky handle") },
                    singleLine = true,
                )
                if (service == SocialService.BLUESKY) {
                    OutlinedTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        label = { Text("App password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                    )
                }
                Text(
                    if (service == SocialService.MASTODON)
                        "Sign in on your instance in the browser. Only HTTPS instances are accepted."
                    else "Use a Bluesky app password, not your main account password.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !loading && identity.isNotBlank() && (service == SocialService.MASTODON || secret.isNotBlank()),
                onClick = {
                    if (service == SocialService.MASTODON) onStartMastodon(identity)
                    else onConnectBluesky(identity, secret)
                },
            ) { Text(if (loading) "Connecting…" else if (service == SocialService.MASTODON) "Continue to sign in" else "Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PostCard(post: TimelinePost, isRead: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(post.accountName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(post.author, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(post.text, style = MaterialTheme.typography.bodyLarge)
            post.images.forEach { image ->
                Spacer(Modifier.height(8.dp))
                AsyncImage(
                    model = image.url,
                    contentDescription = image.altText.ifBlank { "Image in post by ${post.author}" },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(240.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    runCatching { Instant.fromEpochMilliseconds(post.createdAtEpochMillis).toString() }.getOrDefault(""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(if (isRead) "Read" else "Unread", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun PostThreadDialog(post: TimelinePost, controller: FeedController, onDismiss: () -> Unit) {
    var comments by remember(post.accountId, post.id) { mutableStateOf<List<TimelineComment>>(emptyList()) }
    var loading by remember(post.accountId, post.id) { mutableStateOf(true) }
    var error by remember(post.accountId, post.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(post.accountId, post.id) {
        try {
            comments = controller.loadComments(post)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = failure.message ?: "Could not load comments."
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Comments · ${post.author}") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(post.text, style = MaterialTheme.typography.bodyLarge)
                post.images.forEach { image ->
                    AsyncImage(
                        model = image.url,
                        contentDescription = image.altText.ifBlank { "Image in post by ${post.author}" },
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    )
                }
                when {
                    loading -> Text("Loading comments…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    comments.isEmpty() -> Text("No comments yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> comments.forEach { comment ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp)) {
                                Text(comment.author, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(3.dp))
                                Text(comment.text)
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    runCatching { Instant.fromEpochMilliseconds(comment.createdAtEpochMillis).toString() }.getOrDefault(""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private fun postKey(post: TimelinePost): String = "${post.accountId}:${post.id}"
