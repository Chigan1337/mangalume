package com.mangalume.reader.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.Screen
import com.mangalume.reader.privacy.PrivacyPolicy
import com.mangalume.reader.ui.components.IncognitoBanner
import com.mangalume.reader.ui.components.LocalAppImageLoader
import com.mangalume.reader.ui.components.LocalCoverBlur
import com.mangalume.reader.ui.components.PrivacyLockScreen
import com.mangalume.reader.ui.screens.AiSearchScreen
import com.mangalume.reader.ui.screens.DownloadsScreen
import com.mangalume.reader.ui.screens.LibraryScreen
import com.mangalume.reader.ui.screens.OnboardingScreen
import com.mangalume.reader.ui.screens.ReaderScreen
import com.mangalume.reader.ui.screens.SearchScreen
import com.mangalume.reader.ui.screens.SettingsScreen
import com.mangalume.reader.ui.screens.SourcesScreen
import com.mangalume.reader.ui.screens.StatsScreen
import com.mangalume.reader.ui.screens.TitleScreen
import com.mangalume.reader.ui.screens.UpdatesScreen
import kotlinx.coroutines.launch

fun MainTab.label(): String = when (this) {
    MainTab.LIBRARY -> "Библиотека"
    MainTab.UPDATES -> "Обновления"
    MainTab.SEARCH -> "Поиск"
    MainTab.DOWNLOADS -> "Загрузки"
}

fun MainTab.icon(): ImageVector = when (this) {
    MainTab.LIBRARY -> Icons.Rounded.Home
    MainTab.UPDATES -> Icons.Rounded.NewReleases
    MainTab.SEARCH -> Icons.Rounded.Search
    MainTab.DOWNLOADS -> Icons.Rounded.Download
}

private fun screenKey(screen: Screen): String = when (screen) {
    is Screen.Tab -> "tab_${screen.tab.name}"
    is Screen.Title -> "title_${screen.title.key}"
    Screen.Reader -> "reader"
    Screen.Sources -> "sources"
    Screen.Settings -> "settings"
    Screen.AiSearch -> "ai_search"
    Screen.Stats -> "stats"
}

@Composable
fun AppRoot(vm: AppViewModel, activity: ComponentActivity) {
    val onboardingDone by vm.onboardingDone.collectAsStateWithLifecycle()
    val stack by vm.backStack.collectAsStateWithLifecycle()
    val incognito by vm.incognito.collectAsStateWithLifecycle()
    val blurCovers by vm.privacyBlurCovers.collectAsStateWithLifecycle()
    val requirePin by vm.privacyRequirePin.collectAsStateWithLifecycle()
    val hasPin by vm.privacyHasPin.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val stateHolder = rememberSaveableStateHolder()
    val current = stack.lastOrNull() ?: Screen.Tab(MainTab.LIBRARY)

    // ------------------------------------------------------------ PIN lock (on return)
    // Locks only after the app actually went to background (ON_STOP) with "require PIN" enabled and a valid
    // PIN stored, so enabling the setting in Settings never locks the user out immediately. The armed flag
    // is persisted by PrivacyStore: a fresh process / recents-swipe relaunch after backgrounding still locks.
    val lockArmed by vm.privacyLockArmed.collectAsStateWithLifecycle()
    val lockVisible = lockArmed && PrivacyPolicy.shouldLockOnBackground(requirePin, hasPin)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, requirePin, hasPin) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP &&
                PrivacyPolicy.shouldLockOnBackground(requirePin, hasPin)
            ) {
                // Hide the recents preview right away, before the next recomposition applies FLAG_SECURE.
                runCatching { activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                vm.armIncognitoLock()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(requirePin, hasPin) {
        if (!PrivacyPolicy.shouldLockOnBackground(requirePin, hasPin)) vm.disarmIncognitoLock()
    }
    // FLAG_SECURE blocks screenshots and the recents preview while incognito is active or the lock is shown.
    val secureWindow = PrivacyPolicy.shouldBlockScreenshots(incognito, lockVisible)
    DisposableEffect(secureWindow) {
        if (secureWindow) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val msg = vm.messages.receive()
            scope.launch {
                val result = snackbarHostState.showSnackbar(
                    message = msg.text,
                    actionLabel = msg.actionLabel,
                    withDismissAction = false,
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) msg.onAction?.invoke()
            }
        }
    }

    // Back handling: onboarding blocks back, secondary screens pop, non-start tabs return to Library,
    // Library tab does not intercept (app exits). Reader handles its own back.
    BackHandler(enabled = !onboardingDone) { }
    BackHandler(
        enabled = onboardingDone && (
            current is Screen.Title || current is Screen.Sources ||
                current is Screen.Settings || current is Screen.AiSearch || current is Screen.Stats
            )
    ) {
        vm.back()
    }
    BackHandler(enabled = onboardingDone && current is Screen.Tab && current.tab != MainTab.LIBRARY) {
        if (stack.size > 1) vm.back() else vm.selectTab(MainTab.LIBRARY)
    }

    CompositionLocalProvider(
        LocalAppImageLoader provides vm.container.imageLoader,
        LocalCoverBlur provides PrivacyPolicy.shouldBlurCovers(incognito, blurCovers),
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Column(Modifier.fillMaxSize()) {
                if (incognito) {
                    IncognitoBanner(onExit = vm::exitIncognito)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // The banner already covers the status bar area, so inner screens must not pad for it again.
                        .then(
                            if (incognito) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier
                        )
                ) {
                    AnimatedContent(
                        targetState = onboardingDone,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = { fadeIn(tween(320)) togetherWith fadeOut(tween(180)) },
                        label = "rootOnboarding",
                    ) { done ->
                if (!done) {
                    OnboardingScreen(
                        onStart = { adult ->
                            val language = com.mangalume.reader.lang.LanguagePreferences
                                .searchSettings(vm.container.prefs).language
                            vm.applyOnboardingLanguage(language)
                            vm.completeOnboarding(adult)
                        },
                        onLanguageChange = { language -> vm.applyOnboardingLanguage(language) },
                    )
                } else {
                    val screen = stack.lastOrNull() ?: Screen.Tab(MainTab.LIBRARY)
                    if (screen is Screen.Reader) {
                        // Reader keeps its own transient pager state; never restore it into a different chapter.
                        ReaderScreen(vm, activity)
                    } else {
                        stateHolder.SaveableStateProvider(screenKey(screen)) {
                            when (screen) {
                                is Screen.Tab -> AppShell(vm, screen.tab)
                                is Screen.Title -> TitleScreen(vm, screen.title, screen.fromTab)
                                Screen.Sources -> SourcesScreen(vm)
                                Screen.Settings -> SettingsScreen(vm)
                                Screen.AiSearch -> AiSearchScreen(vm)
                                Screen.Stats -> StatsScreen(vm)
                                Screen.Reader -> Unit
                            }
                        }
                    }
                }
            }

                    if (onboardingDone) {
                        val bottomPad = if (current is Screen.Tab) 104.dp else 24.dp
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = bottomPad),
                        ) { data ->
                            Snackbar(
                                snackbarData = data,
                                shape = RoundedCornerShape(18.dp),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                actionColor = MaterialTheme.colorScheme.primary,
                                dismissActionContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (lockVisible) {
                PrivacyLockScreen(
                    onVerify = { pin ->
                        if (vm.verifyIncognitoPin(pin)) {
                            vm.disarmIncognitoLock()
                            true
                        } else {
                            false
                        }
                    },
                    modifier = Modifier.zIndex(10f),
                )
            }
        }
    }
}

@Composable
private fun AppShell(vm: AppViewModel, tab: MainTab) {
    Scaffold(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = { MlBottomBar(current = tab, onSelect = vm::selectTab) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), Color.Transparent)
                        )
                    )
            )
            when (tab) {
                MainTab.LIBRARY -> LibraryScreen(vm)
                MainTab.UPDATES -> UpdatesScreen(vm)
                MainTab.SEARCH -> SearchScreen(vm)
                MainTab.DOWNLOADS -> DownloadsScreen(vm)
            }
        }
    }
}

@Composable
private fun MlBottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = 0.85f), MaterialTheme.colorScheme.background)
                )
            )
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                // selectableGroup: TalkBack treats the four tabs as one single-choice group.
                modifier = Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainTab.entries.forEach { tab ->
                    BottomBarItem(
                        tab = tab,
                        selected = tab == current,
                        onClick = { onSelect(tab) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBarItem(
    tab: MainTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = tween(240),
        label = "navPill",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(240),
        label = "navFg",
    )
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            // Selectable with the Tab role: TalkBack announces the selected state once instead of
            // reading the tab name twice (the icon below is decorative, the label text is present).
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .width(54.dp)
                .height(30.dp)
                .clip(CircleShape)
                .background(pillColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = tab.icon(),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(21.dp),
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = tab.label(),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
