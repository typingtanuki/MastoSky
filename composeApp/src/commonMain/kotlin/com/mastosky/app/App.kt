package com.mastosky.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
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

private enum class AppScreen { TIMELINE, SETTINGS, BOOKMARKS, DETAIL }

private val AccountColorPalette = listOf(
    Color(0xFFB6445A),
    Color(0xFF2978B8),
    Color(0xFF3B8655),
    Color(0xFFB46C12),
    Color(0xFF7956A8),
    Color(0xFF197F82),
    Color(0xFFB24D91),
    Color(0xFF5E68B4),
)
private val PostUrlPattern = Regex("""https?://[^\s<>"']+|www\.[^\s<>"']+""", RegexOption.IGNORE_CASE)

@Composable
fun App() {
    val controller = remember { FeedController() }
    val state by controller.state.collectAsState()
    val callbackUri by oauthCallback.collectAsState()
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(AppScreen.TIMELINE) }
    var showAddAccount by remember { mutableStateOf(false) }
    var accountToRemove by remember { mutableStateOf<SocialAccount?>(null) }
    var selectedPost by remember { mutableStateOf<TimelinePost?>(null) }
    var pendingLink by remember { mutableStateOf<String?>(null) }
    var detailReturnScreen by remember { mutableStateOf(AppScreen.TIMELINE) }
    val timeline = state.timeline
    val listState = rememberLazyListState()
    val bookmarksListState = rememberLazyListState()
    val bookmarkedPostKeys = remember(state.bookmarks) { state.bookmarks.mapTo(HashSet()) { it.post.bookmarkKey() } }
    val settledPostImages = remember { mutableStateMapOf<String, Boolean>() }
    val revealedPostKeys = remember { mutableStateMapOf<String, Boolean>() }
    val bottomRefreshConnection = rememberBottomPullToRefreshConnection(
        listState = listState,
        isRefreshing = state.loading,
        onRefresh = { scope.launch { controller.refresh() } },
    )
    val firstUnreadIndex = timeline.resumeIndex()
    val firstUnreadListIndex = firstUnreadIndex?.plus(if (state.olderCursors.isEmpty()) 0 else 1)
    val showUnreadJump by remember(listState, firstUnreadListIndex, screen) {
        derivedStateOf {
            screen == AppScreen.TIMELINE &&
                firstUnreadListIndex != null &&
                listState.layoutInfo.visibleItemsInfo.none { it.index == firstUnreadListIndex }
        }
    }
    val colorScheme = if (isSystemInDarkTheme()) DarkPalette else LightPalette
    val accountColors = remember(state.accounts) {
        state.accounts.mapIndexed { index, account ->
            account.id to AccountColorPalette[index % AccountColorPalette.size]
        }.toMap()
    }
    val closeDetail = {
        selectedPost = null
        screen = detailReturnScreen
    }
    PlatformBackHandler(enabled = true) {
        when (screen) {
            AppScreen.DETAIL -> closeDetail()
            AppScreen.SETTINGS, AppScreen.BOOKMARKS -> screen = AppScreen.TIMELINE
            AppScreen.TIMELINE -> scope.launch { controller.refresh() }
        }
    }
    var positionedAtResume by remember { mutableStateOf(false) }

    LaunchedEffect(controller) { controller.refresh() }
    LaunchedEffect(callbackUri) {
        callbackUri?.let {
            controller.completeMastodonLogin(it)
            updateOAuthCallback(null)
        }
    }
    LaunchedEffect(listState, state.posts, screen, state.preferences.hideImages) {
        if (screen != AppScreen.TIMELINE) return@LaunchedEffect
        if (state.posts.isNotEmpty() && !positionedAtResume) {
            firstUnreadListIndex?.let { listState.scrollToItem(it) }
            positionedAtResume = true
        }
        if (state.posts.isEmpty()) return@LaunchedEffect
        val currentPosts = timeline.posts.associateBy(::postKey)
        val pendingReadKeys = mutableSetOf<String>()
        var previousVisibleKeys = emptySet<String>()
        snapshotFlow {
            Triple(
                listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet(),
                listState.isScrollInProgress,
                settledPostImages.keys.toSet() + revealedPostKeys.keys.toSet(),
            )
        }.collect { (visibleKeys, isScrolling, readinessKeys) ->
            if (isScrolling) pendingReadKeys += previousVisibleKeys - visibleKeys
            val readyToMark = pendingReadKeys.filter { key ->
                key !in visibleKeys && currentPosts[key]?.let { post ->
                    (post.contentWarning.isNullOrBlank() || key in readinessKeys) &&
                        (state.preferences.hideImages || post.images.isEmpty() ||
                            postImageReadinessKey(post) in readinessKeys)
                } == true
            }
            readyToMark.mapNotNull(currentPosts::get).forEach { post ->
                controller.markRead(post)
                settledPostImages.remove(postImageReadinessKey(post))
                revealedPostKeys.remove(postKey(post))
            }
            pendingReadKeys.removeAll(readyToMark.toSet())
            previousVisibleKeys = visibleKeys
        }
    }

    MaterialTheme(colorScheme = colorScheme) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (screen == AppScreen.DETAIL) {
                selectedPost?.let { post ->
                    PostThreadScreen(
                        post = post,
                        controller = controller,
                        preferences = state.preferences,
                        isBookmarked = post.bookmarkKey() in bookmarkedPostKeys,
                        isContentRevealed = post.contentWarning.isNullOrBlank() || postKey(post) in revealedPostKeys,
                        onBookmarkClick = { controller.toggleBookmark(post) },
                        onRevealContent = { revealedPostKeys[postKey(post)] = true },
                        onRequestLinkConfirmation = { pendingLink = it },
                        onBack = closeDetail,
                    )
                }
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (screen != AppScreen.TIMELINE) {
                            IconButton(onClick = { screen = AppScreen.TIMELINE }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to timeline")
                            }
                        }
                        Column(Modifier.padding(top = 6.dp)) {
                            Text(
                                when (screen) {
                                    AppScreen.TIMELINE -> "MastoSky"
                                    AppScreen.SETTINGS -> "Settings"
                                    AppScreen.BOOKMARKS -> "Bookmarks"
                                    AppScreen.DETAIL -> "Post details"
                                },
                                style = MaterialTheme.typography.headlineMedium,
                            )
                            if (screen == AppScreen.TIMELINE) {
                                Text("One timeline · oldest to newest", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    when (screen) {
                        AppScreen.TIMELINE -> Row {
                            IconButton(onClick = { screen = AppScreen.BOOKMARKS }) {
                                Icon(Icons.Outlined.BookmarkBorder, contentDescription = "Bookmarks")
                            }
                            IconButton(onClick = { screen = AppScreen.SETTINGS }) {
                                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                            }
                        }
                        AppScreen.SETTINGS -> Button(onClick = { showAddAccount = true }, enabled = !state.loading) {
                            Text("Add account")
                        }
                        AppScreen.BOOKMARKS, AppScreen.DETAIL -> Unit
                    }
                }
                state.error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                when (screen) {
                    AppScreen.TIMELINE -> Box(
                        Modifier.fillMaxWidth().weight(1f).nestedScroll(bottomRefreshConnection),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (state.olderCursors.isNotEmpty()) {
                                item("load-older") {
                                    TextButton(
                                        enabled = !state.loading,
                                        onClick = { scope.launch { controller.loadOlder() } },
                                    ) {
                                        Text(if (state.loadingOlder) "Loading older posts…" else "Load older posts")
                                    }
                                }
                            }
                            if (timeline.posts.isEmpty() &&
                                (state.loading || state.accounts.isEmpty() || state.olderCursors.isNotEmpty())
                            ) {
                                item("empty") {
                                    Text(
                                        when {
                                            state.loading -> "Syncing accounts…"
                                            state.accounts.isEmpty() -> "Add an account in Settings to load your timeline."
                                            state.olderCursors.isNotEmpty() -> "No unread posts on this page. Load older posts to continue."
                                            else -> "Inbox 0 · no unread posts from the last 45 days."
                                        },
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 16.dp),
                                    )
                                }
                            }
                            items(timeline.posts, key = { post -> postKey(post) }) { post ->
                                PostCard(
                                    post = post,
                                    accountColor = accountColors[post.accountId] ?: MaterialTheme.colorScheme.primary,
                                    isBookmarked = post.bookmarkKey() in bookmarkedPostKeys,
                                    isContentRevealed = post.contentWarning.isNullOrBlank() || postKey(post) in revealedPostKeys,
                                    hideImages = state.preferences.hideImages,
                                    hideHashtags = state.preferences.hideHashtags,
                                    confirmLinkOpening = state.preferences.confirmLinkOpening,
                                    onBookmarkClick = { controller.toggleBookmark(post) },
                                    onRevealContent = { revealedPostKeys[postKey(post)] = true },
                                    onRequestLinkConfirmation = { pendingLink = it },
                                    onImagesSettled = { settledPostImages[postImageReadinessKey(post)] = true },
                                    onClick = {
                                        detailReturnScreen = AppScreen.TIMELINE
                                        selectedPost = post
                                        screen = AppScreen.DETAIL
                                    },
                                )
                            }
                            if (!state.loading && state.accounts.isNotEmpty()) {
                                item("caught-up") {
                                    Box(
                                        Modifier.fillMaxWidth().fillParentMaxHeight(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text("You are all caught up", style = MaterialTheme.typography.headlineSmall)
                                            if (state.olderCursors.isNotEmpty()) {
                                                Spacer(Modifier.height(8.dp))
                                                TextButton(onClick = { scope.launch { controller.loadOlder() } }) {
                                                    Text("Load older posts")
                                                }
                                            }
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                "Pull up from the bottom to refresh",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            } else {
                                item("refresh-hint") {
                                    Text(
                                        if (state.loading && !state.loadingOlder) "Refreshing…" else "Pull up from the bottom to refresh",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                    )
                                }
                            }
                        }
                        if (showUnreadJump) {
                            Button(
                                onClick = {
                                    firstUnreadListIndex?.let { index -> scope.launch { listState.animateScrollToItem(index) } }
                                },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                            ) {
                                Text("Jump to first unread")
                            }
                        }
                    }
                    AppScreen.SETTINGS -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item("pref-show-reposts") {
                            PreferenceToggle(
                                title = "Show reposts",
                                description = "Include reposts in the timeline.",
                                checked = state.preferences.showReposts,
                                onCheckedChange = {
                                    controller.updatePreferences(state.preferences.copy(showReposts = it))
                                },
                            )
                        }
                        item("pref-hide-hashtags") {
                            PreferenceToggle(
                                title = "Hide hashtags",
                                description = "Remove hashtag tokens from post text.",
                                checked = state.preferences.hideHashtags,
                                onCheckedChange = {
                                    controller.updatePreferences(state.preferences.copy(hideHashtags = it))
                                },
                            )
                        }
                        item("pref-hide-images") {
                            PreferenceToggle(
                                title = "Hide images",
                                description = "Do not load or display post images.",
                                checked = state.preferences.hideImages,
                                onCheckedChange = {
                                    controller.updatePreferences(state.preferences.copy(hideImages = it))
                                },
                            )
                        }
                        item("pref-confirm-links") {
                            PreferenceToggle(
                                title = "Confirm before opening links",
                                description = "Ask before opening a post link in another app.",
                                checked = state.preferences.confirmLinkOpening,
                                onCheckedChange = {
                                    controller.updatePreferences(state.preferences.copy(confirmLinkOpening = it))
                                },
                            )
                        }
                        item("accounts-header") {
                            Text("Accounts", style = MaterialTheme.typography.titleMedium)
                        }
                        if (state.accounts.isEmpty()) {
                            item("empty-accounts") {
                                Text("No accounts connected. Add a Mastodon or Bluesky account to get started.")
                            }
                        } else {
                            items(state.accounts, key = { it.id }) { account ->
                                AccountSettingsCard(
                                    account = account,
                                    accountColor = accountColors[account.id] ?: MaterialTheme.colorScheme.primary,
                                    enabled = !state.loading,
                                    onRenew = { scope.launch { controller.renewAccount(account) } },
                                    onRemove = { accountToRemove = account },
                                )
                            }
                        }
                    }
                    AppScreen.BOOKMARKS -> LazyColumn(
                        state = bookmarksListState,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (state.bookmarks.isEmpty()) {
                            item("empty-bookmarks") {
                                Text("No bookmarked posts yet.")
                            }
                        }
                        items(state.bookmarks, key = { "bookmark:${it.post.bookmarkKey()}" }) { bookmark ->
                            val post = bookmark.post
                            PostCard(
                                post = post,
                                accountColor = accountColors[post.accountId] ?: MaterialTheme.colorScheme.primary,
                                isBookmarked = true,
                                isContentRevealed = post.contentWarning.isNullOrBlank() || postKey(post) in revealedPostKeys,
                                hideImages = state.preferences.hideImages,
                                hideHashtags = state.preferences.hideHashtags,
                                confirmLinkOpening = state.preferences.confirmLinkOpening,
                                onBookmarkClick = { controller.toggleBookmark(post) },
                                onRevealContent = { revealedPostKeys[postKey(post)] = true },
                                onRequestLinkConfirmation = { pendingLink = it },
                                onClick = {
                                    detailReturnScreen = AppScreen.BOOKMARKS
                                    selectedPost = post
                                    screen = AppScreen.DETAIL
                                },
                            )
                        }
                    }
                    AppScreen.DETAIL -> Unit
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
    pendingLink?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingLink = null },
            title = { Text("Open link?") },
            text = { Text(url) },
            confirmButton = {
                TextButton(onClick = {
                    pendingLink = null
                    uriHandler.openUri(url)
                }) { Text("Open") }
            },
            dismissButton = {
                TextButton(onClick = { pendingLink = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun rememberBottomPullToRefreshConnection(
    listState: androidx.compose.foundation.lazy.LazyListState,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
): NestedScrollConnection {
    val refreshingState = rememberUpdatedState(isRefreshing)
    val refreshAction = rememberUpdatedState(onRefresh)
    val thresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
    return remember(listState, thresholdPx) {
        object : NestedScrollConnection {
            private var pullDistancePx = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) pullDistancePx = 0f
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                val atBottom = listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward
                if (source == NestedScrollSource.UserInput && atBottom && available.y < 0f &&
                    !refreshingState.value
                ) {
                    pullDistancePx += -available.y
                    if (pullDistancePx >= thresholdPx) {
                        pullDistancePx = 0f
                        refreshAction.value()
                    }
                } else {
                    pullDistancePx = 0f
                }
                return Offset.Zero
            }
        }
    }
}

@Composable
private fun PreferenceToggle(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AccountSettingsCard(
    account: SocialAccount,
    accountColor: Color,
    enabled: Boolean,
    onRenew: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .drawWithContent {
                drawContent()
                drawRect(accountColor, topLeft = Offset.Zero, size = Size(5.dp.toPx(), size.height))
            },
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 14.dp)) {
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
private fun PostCard(
    post: TimelinePost,
    accountColor: Color,
    isBookmarked: Boolean,
    isContentRevealed: Boolean,
    hideImages: Boolean,
    hideHashtags: Boolean,
    confirmLinkOpening: Boolean,
    onBookmarkClick: () -> Unit,
    onRevealContent: () -> Unit,
    onRequestLinkConfirmation: (String) -> Unit,
    onImagesSettled: () -> Unit = {},
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .drawWithContent {
                drawContent()
                drawRect(accountColor, topLeft = Offset.Zero, size = Size(5.dp.toPx(), size.height))
            },
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(post.author, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (post.isRepost) {
                    Icon(
                        Icons.Outlined.Repeat,
                        contentDescription = post.repostedBy?.let { "Reposted by $it" } ?: "Reposted",
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onBookmarkClick) {
                    Icon(
                        if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                        contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark post",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            if (!isContentRevealed && !post.contentWarning.isNullOrBlank()) {
                ContentWarningCard(post.contentWarning, onRevealContent)
            } else {
                PostText(post.text, post.links, hideHashtags, confirmLinkOpening, onRequestLinkConfirmation)
                PostImages(post, showAltText = false, hideImages = hideImages, onImagesSettled = onImagesSettled)
                PostMedia(post.media)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                runCatching { Instant.fromEpochMilliseconds(post.createdAtEpochMillis).toString() }.getOrDefault(""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PostImages(
    post: TimelinePost,
    showAltText: Boolean,
    hideImages: Boolean,
    onImagesSettled: () -> Unit = {},
) {
    if (hideImages) {
        if (showAltText) post.images.forEach { image ->
            if (image.altText.isNotBlank()) ImageAltText(image.altText)
        }
        return
    }
    val settledIndices = remember(post.images) { mutableSetOf<Int>() }
    post.images.forEachIndexed { index, image ->
        Spacer(Modifier.height(8.dp))
        AsyncImage(
            model = image.url,
            contentDescription = image.altText.ifBlank { "Image in post by ${post.author}" },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = if (showAltText) 420.dp else 280.dp),
            onState = { state ->
                if (state is AsyncImagePainter.State.Success || state is AsyncImagePainter.State.Error) {
                    if (settledIndices.add(index) && settledIndices.size == post.images.size) onImagesSettled()
                }
            },
        )
        if (showAltText && image.altText.isNotBlank()) ImageAltText(image.altText)
    }
}

@Composable
private fun ImageAltText(text: String) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            "Alt text",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PostText(
    text: String,
    links: List<PostLink>,
    hideHashtags: Boolean,
    confirmLinkOpening: Boolean,
    onRequestLinkConfirmation: (String) -> Unit,
) {
    val (visibleText, explicitLinks) = remember(text, links, hideHashtags) {
        filterPostText(text, links, hideHashtags)
    }
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(visibleText, explicitLinks, linkColor, confirmLinkOpening, onRequestLinkConfirmation) {
        val detectedUrls = PostUrlPattern.findAll(visibleText).mapNotNull { match ->
            val punctuation = match.value.takeLastWhile { it in ".,!?;:)]}" }
            val label = match.value.dropLast(punctuation.length)
            if (label.isEmpty()) return@mapNotNull null
            val end = match.range.first + label.length
            if (explicitLinks.any { it.start < end && it.end > match.range.first }) return@mapNotNull null
            PostLink(match.range.first, end, if (label.startsWith("www.", ignoreCase = true)) "https://$label" else label)
        }.toList()
        val allLinks = (explicitLinks + detectedUrls).sortedBy { it.start }
        buildAnnotatedString {
            var cursor = 0
            allLinks.forEach { linkInfo ->
                if (linkInfo.start < cursor || linkInfo.end > visibleText.length) return@forEach
                append(visibleText.substring(cursor, linkInfo.start))
                val target = linkInfo.url
                val styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                val link = if (confirmLinkOpening) {
                    LinkAnnotation.Url(target, styles) { onRequestLinkConfirmation(target) }
                } else {
                    LinkAnnotation.Url(target, styles)
                }
                withLink(link) { append(visibleText.substring(linkInfo.start, linkInfo.end)) }
                cursor = linkInfo.end
            }
            append(visibleText.substring(cursor))
        }
    }
    Text(text = annotated, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun ContentWarningCard(warning: String?, onReveal: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            warning?.takeIf { it.isNotBlank() } ?: "Sensitive content",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onReveal) { Text("Show content") }
    }
}

@Composable
private fun PostMedia(media: List<TimelineMedia>) {
    media.forEach { item ->
        if (item.altText.isNotBlank()) {
            Text(item.altText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        InlineMediaPlayer(item)
    }
}

@Composable
private fun PostThreadScreen(
    post: TimelinePost,
    controller: FeedController,
    preferences: AppPreferences,
    isBookmarked: Boolean,
    isContentRevealed: Boolean,
    onBookmarkClick: () -> Unit,
    onRevealContent: () -> Unit,
    onRequestLinkConfirmation: (String) -> Unit,
    onBack: () -> Unit,
) {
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
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Post details", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onBookmarkClick) {
                Icon(
                    if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark post",
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "post") {
                Column {
                    Text(post.author, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    if (!isContentRevealed && !post.contentWarning.isNullOrBlank()) {
                        ContentWarningCard(post.contentWarning, onRevealContent)
                    } else {
                        PostText(post.text, post.links, preferences.hideHashtags, preferences.confirmLinkOpening, onRequestLinkConfirmation)
                        PostImages(post, showAltText = true, hideImages = preferences.hideImages)
                        PostMedia(post.media)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        runCatching { Instant.fromEpochMilliseconds(post.createdAtEpochMillis).toString() }.getOrDefault(""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(key = "comments-header") {
                Text("Comments", style = MaterialTheme.typography.titleMedium)
            }
            when {
                loading -> item(key = "comments-loading") {
                    Text("Loading comments…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                error != null -> item(key = "comments-error") {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
                comments.isEmpty() -> item(key = "comments-empty") {
                    Text("No comments yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> items(comments, key = { it.id }) { comment ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (comment.author == post.author) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        ),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(comment.author, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(4.dp))
                            PostText(
                                comment.text,
                                comment.links,
                                preferences.hideHashtags,
                                preferences.confirmLinkOpening,
                                onRequestLinkConfirmation,
                            )
                            Spacer(Modifier.height(4.dp))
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
    }
}

private fun postKey(post: TimelinePost): String = "${post.accountId}:${post.id}"

private fun postImageReadinessKey(post: TimelinePost): String =
    "${postKey(post)}\u0000${post.images.joinToString("\u0000") { it.url }}"

@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
