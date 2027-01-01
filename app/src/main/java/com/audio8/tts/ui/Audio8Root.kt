@file:OptIn(ExperimentalFoundationApi::class)

package com.audio8.tts.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.audio8.tts.ui.components.monoClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.audio8.tts.ui.components.GlobalMessageHost
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoMiniPlayer
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.history.HistoryScreen
import com.audio8.tts.ui.models.DownloadSourcesScreen
import com.audio8.tts.ui.models.ModelManagerScreen
import com.audio8.tts.ui.settings.AdvancedScreen
import com.audio8.tts.ui.settings.PrivacyGate
import com.audio8.tts.ui.settings.SettingsScreen
import com.audio8.tts.ui.settings.StorageScreen
import com.audio8.tts.ui.studio.StudioScreen
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import com.audio8.tts.ui.update.UpdateSheet
import com.audio8.tts.ui.voices.CloneScreen
import com.audio8.tts.ui.voices.VoicesScreen
import com.audio8.tts.ui.voices.cloneAudioStamp
import kotlinx.coroutines.delay

private val PRIMARY_TABS = listOf(Audio8Tab.STUDIO, Audio8Tab.VOICES, Audio8Tab.HISTORY)

@Composable
fun Audio8Root(
    state: Audio8UiState,
    actions: Audio8Actions,
    modifier: Modifier = Modifier,
) {
    MonoTheme(themeMode = state.themeMode) {
        val c = LocalMonoColors.current
        val animationsEnabled = LocalAnimationsEnabled.current

        Box(modifier.fillMaxSize().background(c.bg)) {
            if (state.booting) {
                // Persisted state (voices, history, model checks) is still loading off the main
                // thread; render only the themed background so startup never flashes empty content.
            } else if (!state.privacyAccepted) {
                PrivacyGate(onAccept = actions.onAcceptPrivacy, modifier = Modifier.fillMaxSize())
            } else {
                MainAppShell(
                    state = state,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                )

                // Advanced panel overlay (full screen, covers secondary stack too)
                AnimatedVisibility(
                    visible = state.advancedUnlocked && state.advancedOpen,
                    enter = if (animationsEnabled) {
                        fadeIn(MonoMotion.crossfade) + slideInVertically(
                            MonoMotion.slideOffset,
                        ) { (it * 0.06f).toInt() }
                    } else {
                        fadeIn(MonoMotion.crossfade)
                    },
                    exit = if (animationsEnabled) {
                        fadeOut(MonoMotion.crossfade) + slideOutVertically(
                            MonoMotion.slideOffset,
                        ) { (it * 0.06f).toInt() }
                    } else {
                        fadeOut(MonoMotion.crossfade)
                    },
                    modifier = Modifier.fillMaxSize().zIndex(10f),
                ) {
                    Box(Modifier.fillMaxSize().background(c.bg)) {
                        AdvancedScreen(state = state, actions = actions)
                    }
                }

                // Update panel (bottom sheet) lives above every route so a release offer can be
                // surfaced from the launch check no matter which page is open.
                if (state.update.sheetOpen && state.update.update != null) {
                    UpdateSheet(state = state.update, actions = actions)
                }
            }
        }
    }
}

@Composable
private fun MainAppShell(
    state: Audio8UiState,
    actions: Audio8Actions,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val saveableStateHolder = rememberSaveableStateHolder()

    var primaryTab by rememberSaveable { mutableStateOf(Audio8Tab.STUDIO) }
    val secondaryStack = rememberSaveable(
        saver = Saver<androidx.compose.runtime.snapshots.SnapshotStateList<String>, ArrayList<String>>(
            save = { ArrayList(it.toList()) },
            restore = { saved ->
                val list = androidx.compose.runtime.mutableStateListOf<String>()
                list.addAll(saved)
                list
            },
        ),
    ) {
        mutableStateListOf<String>()
    }

    var navForward by remember { mutableStateOf(true) }
    var consumedAudioStamp by rememberSaveable { mutableStateOf<String?>(null) }

    fun pushSecondary(route: String) {
        navForward = true
        if (secondaryStack.lastOrNull() != route) secondaryStack.add(route)
    }

    fun selectPrimary(tab: Audio8Tab) {
        secondaryStack.clear()
        if (state.clone.isRecording) actions.onStopRecording()
        primaryTab = tab
        if (state.tab != tab) actions.onSelectTab(tab)
    }

    fun popSecondary() {
        if (secondaryStack.isNotEmpty()) {
            val popped = secondaryStack.removeAt(secondaryStack.lastIndex)
            navForward = false
            if (popped == "clone" && state.clone.isRecording) actions.onStopRecording()
            if (secondaryStack.isEmpty() && state.tab != primaryTab) {
                actions.onSelectTab(primaryTab)
            }
        }
    }

    // External Audio8Tab compatibility mapping (controller or external callers setting legacy tabs).
    LaunchedEffect(state.tab) {
        when (state.tab) {
            Audio8Tab.STUDIO, Audio8Tab.VOICES, Audio8Tab.HISTORY -> {
                if (primaryTab != state.tab) primaryTab = state.tab
            }
            Audio8Tab.CLONE -> pushSecondary("clone")
            Audio8Tab.MODELS -> pushSecondary("models")
            Audio8Tab.SETTINGS -> pushSecondary("settings")
        }
    }

    val isCloneTop = secondaryStack.lastOrNull() == "clone"
    var insideCloneVisit by remember { mutableStateOf(false) }
    var cloneBaselineSavedId by remember { mutableStateOf<String?>(null) }

    // Clone save landing: only trigger on a NEW lastSavedVoiceId produced during THIS visit.
    LaunchedEffect(isCloneTop, state.clone.lastSavedVoiceId) {
        if (isCloneTop) {
            if (!insideCloneVisit) {
                insideCloneVisit = true
                cloneBaselineSavedId = state.clone.lastSavedVoiceId
            } else {
                val savedId = state.clone.lastSavedVoiceId
                if (savedId != null && savedId != cloneBaselineSavedId) {
                    insideCloneVisit = false
                    cloneBaselineSavedId = savedId
                    consumedAudioStamp = cloneAudioStamp(state.clone.audio)
                    // Clear draft text & controller's lastSavedVoiceId marker so the draft is considered saved.
                    actions.onCloneNameChange("")
                    actions.onCloneTextChange("")
                    secondaryStack.clear()
                    primaryTab = Audio8Tab.STUDIO
                    if (state.tab != Audio8Tab.STUDIO) actions.onSelectTab(Audio8Tab.STUDIO)
                }
            }
        } else {
            insideCloneVisit = false
        }
    }

    val advancedVisible = state.advancedUnlocked && state.advancedOpen
    val backAction: (() -> Unit)? = when {
        advancedVisible -> ({ actions.onCloseAdvanced() })
        secondaryStack.isNotEmpty() -> ({ popSecondary() })
        primaryTab != Audio8Tab.STUDIO -> ({ selectPrimary(Audio8Tab.STUDIO) })
        else -> null
    }
    BackHandler(enabled = backAction != null) { backAction?.invoke() }

    val showMiniPlayer = state.playback.isPlaying &&
        !(primaryTab == Audio8Tab.STUDIO && secondaryStack.isEmpty() && !advancedVisible &&
            state.playback.target == PlaybackTarget.RESULT) &&
        !(state.playback.target == PlaybackTarget.RESULT && state.synthesis.phase.isActive)

    Box(modifier = modifier.background(c.bg)) {
        // Primary shell (always composed underneath secondary overlays so tab state & scroll survive).
        Column(
            Modifier
                .fillMaxSize()
                .background(c.bg)
                .then(if (secondaryStack.isNotEmpty() || advancedVisible) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                GlobalMessageHost(
                    state = state,
                    actions = actions,
                    onOpenModels = { pushSecondary("models") },
                    onOpenClone = { pushSecondary("clone") },
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                val activePrimary = if (primaryTab in PRIMARY_TABS) primaryTab else Audio8Tab.STUDIO
                // Directional tab transition: moving right slides the new page in from the right
                // and pushes the old one slightly left, so tab order (工作室 → 音色 → 历史) is felt.
                AnimatedContent(
                    targetState = activePrimary,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        if (!animationsEnabled) {
                            fadeIn(MonoMotion.crossfade) togetherWith fadeOut(MonoMotion.crossfade)
                        } else {
                            val dir = if (PRIMARY_TABS.indexOf(targetState) >= PRIMARY_TABS.indexOf(initialState)) 1 else -1
                            (
                                fadeIn(MonoMotion.enter) + slideInHorizontally(MonoMotion.tabSwitchOffset) { w -> dir * (w * 0.14f).toInt() }
                                ) togetherWith (
                                fadeOut(MonoMotion.exit) + slideOutHorizontally(MonoMotion.exitOffset) { w -> -dir * (w * 0.07f).toInt() }
                                )
                        }
                    },
                    label = "primaryTabContent",
                ) { tab ->
                    SaveableStateProvider(key = tab.name, holder = saveableStateHolder) {
                        when (tab) {
                            Audio8Tab.STUDIO -> StudioScreen(
                                state = state,
                                actions = actions,
                                onOpenModelsPage = { pushSecondary("models") },
                                onOpenClonePage = { pushSecondary("clone") },
                                onOpenSettings = { pushSecondary("settings") },
                                modifier = Modifier.fillMaxSize(),
                            )
                            Audio8Tab.VOICES -> VoicesScreen(
                                state = state,
                                actions = actions,
                                onOpenClonePage = { pushSecondary("clone") },
                                onOpenSettings = { pushSecondary("settings") },
                                onOpenModelsPage = { pushSecondary("models") },
                                modifier = Modifier.fillMaxSize(),
                            )
                            Audio8Tab.HISTORY -> HistoryScreen(
                                state = state,
                                actions = actions,
                                onOpenSettings = { pushSecondary("settings") },
                                modifier = Modifier.fillMaxSize(),
                            )
                            else -> Unit
                        }
                    }
                }
            }

            // Bottom region: Mini Player above bottom nav; both move together above IME.
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
            ) {
                AnimatedVisibility(
                    visible = showMiniPlayer,
                    enter = if (animationsEnabled) {
                        fadeIn(MonoMotion.enter) + slideInVertically(MonoMotion.enterOffset) { (it * 0.35f).toInt() }
                    } else {
                        fadeIn(MonoMotion.crossfade)
                    },
                    exit = if (animationsEnabled) {
                        fadeOut(MonoMotion.exit) + slideOutVertically(MonoMotion.exitOffset) { (it * 0.35f).toInt() }
                    } else {
                        fadeOut(MonoMotion.crossfade)
                    },
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(c.bg)
                            .padding(horizontal = 16.dp)
                            .padding(top = 6.dp, bottom = 8.dp),
                    ) {
                        MonoMiniPlayer(
                            state = state,
                            actions = actions,
                            onOpenContext = {
                                when (state.playback.target) {
                                    PlaybackTarget.RESULT -> {
                                        secondaryStack.clear()
                                        primaryTab = Audio8Tab.STUDIO
                                        if (state.tab != Audio8Tab.STUDIO) actions.onSelectTab(Audio8Tab.STUDIO)
                                    }
                                    PlaybackTarget.HISTORY -> {
                                        secondaryStack.clear()
                                        primaryTab = Audio8Tab.HISTORY
                                        if (state.tab != Audio8Tab.HISTORY) actions.onSelectTab(Audio8Tab.HISTORY)
                                    }
                                    PlaybackTarget.VOICE_REFERENCE -> {
                                        secondaryStack.clear()
                                        primaryTab = Audio8Tab.VOICES
                                        if (state.tab != Audio8Tab.VOICES) actions.onSelectTab(Audio8Tab.VOICES)
                                    }
                                    PlaybackTarget.CLONE_REFERENCE -> pushSecondary("clone")
                                    PlaybackTarget.NONE -> Unit
                                }
                            },
                        )
                    }
                }

                MonoBottomBar(
                    selected = primaryTab,
                    onSelect = { tab ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (tab != primaryTab || secondaryStack.isNotEmpty()) {
                            selectPrimary(tab)
                        }
                    },
                )
            }
        }

        // Secondary route stack rendered above primary shell.
        val density = LocalDensity.current
        val pushSlidePx = with(density) { 24.dp.roundToPx() } // retained for layout stability
        AnimatedContent(
            targetState = secondaryStack.lastOrNull(),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(5f)
                .then(if (advancedVisible) Modifier.clearAndSetSemantics {} else Modifier),
            transitionSpec = {
                val pushVerticalSpec = MonoMotion.slideOffset
                when {
                    !animationsEnabled -> fadeIn(MonoMotion.crossfade) togetherWith fadeOut(MonoMotion.crossfade)
                    navForward -> (
                        fadeIn(MonoMotion.enter) + slideInHorizontally(MonoMotion.enterOffset) { (it * 0.24f).toInt() }
                        ) togetherWith (
                        fadeOut(MonoMotion.exit) + slideOutHorizontally(MonoMotion.exitOffset) { (-it * 0.12f).toInt() }
                        )
                    else -> (
                        fadeIn(MonoMotion.enter) + slideInHorizontally(MonoMotion.enterOffset) { (-it * 0.14f).toInt() }
                        ) togetherWith (
                        fadeOut(MonoMotion.exit) + slideOutHorizontally(MonoMotion.exitOffset) { (it * 0.24f).toInt() }
                        )
                }
            },
            contentAlignment = Alignment.TopCenter,
            label = "secondaryStack",
        ) { route ->
            if (route != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.bg),
                ) {
                    when (route) {
                        "settings" -> SettingsScreen(
                            state = state,
                            actions = actions,
                            onBack = { popSecondary() },
                            onOpenModels = { pushSecondary("models") },
                            onOpenStorage = { pushSecondary("storage") },
                            modifier = Modifier.fillMaxSize(),
                        )
                        "models" -> ModelManagerScreen(
                            state = state,
                            actions = actions,
                            onBack = { popSecondary() },
                            onOpenSources = { pushSecondary("sources") },
                            modifier = Modifier.fillMaxSize(),
                        )
                        "sources" -> DownloadSourcesScreen(
                            state = state,
                            actions = actions,
                            onBack = { popSecondary() },
                            modifier = Modifier.fillMaxSize(),
                        )
                        "storage" -> StorageScreen(
                            state = state,
                            actions = actions,
                            onBack = { popSecondary() },
                            modifier = Modifier.fillMaxSize(),
                        )
                        "clone" -> CloneScreen(
                            state = state,
                            actions = actions,
                            onBack = { popSecondary() },
                            consumedAudioStamp = consumedAudioStamp,
                            modifier = Modifier.fillMaxSize(),
                        )
                        else -> popSecondaryOnInvalid(route) { popSecondary() }
                    }
                }
            } else {
                Spacer(Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun popSecondaryOnInvalid(route: String, pop: () -> Unit) {
    LaunchedEffect(route) { pop() }
}

@Composable
private fun SaveableStateProvider(
    key: String,
    holder: SaveableStateHolder,
    content: @Composable () -> Unit,
) {
    holder.SaveableStateProvider(key, content)
}

@Composable
private fun MonoBottomBar(
    selected: Audio8Tab,
    onSelect: (Audio8Tab) -> Unit,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current

    Column(Modifier.fillMaxWidth().background(c.bg)) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 44.dp)
                .padding(top = 2.dp, bottom = 12.dp)
                .height(com.audio8.tts.ui.theme.MonoDimens.buttonHeight)
                .clip(CircleShape)
                .background(c.tonal),
        ) {
            val selectedIndex = PRIMARY_TABS.indexOf(selected).coerceAtLeast(0)
            val indicatorPos = remember { Animatable(selectedIndex.toFloat()) }
            LaunchedEffect(selectedIndex, animationsEnabled) {
                if (animationsEnabled) {
                    indicatorPos.animateTo(
                        selectedIndex.toFloat(),
                        spring(dampingRatio = 0.82f, stiffness = 430f, visibilityThreshold = 0.001f),
                    )
                } else {
                    indicatorPos.snapTo(selectedIndex.toFloat())
                }
            }

            Canvas(Modifier.fillMaxSize()) {
                val pad = 4.dp.toPx()
                val innerH = size.height - pad * 2f
                val slotW = (size.width - pad * 2f) / PRIMARY_TABS.size
                val left = pad + slotW * indicatorPos.value
                drawRoundRect(
                    color = c.fg,
                    topLeft = Offset(left, pad),
                    size = Size(slotW, innerH),
                    cornerRadius = CornerRadius(innerH / 2f, innerH / 2f),
                )
            }

            Row(Modifier.fillMaxSize()) {
                PRIMARY_TABS.forEach { tab ->
                    val isSelected = selected == tab
                    val labelColor by animateColorAsState(
                        targetValue = if (isSelected) c.bg else c.fgSecondary,
                        animationSpec = MonoMotion.fastColor,
                        label = "tabLabelColor",
                    )
                    val labelScale by animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0.95f,
                        animationSpec = if (animationsEnabled) MonoMotion.chipPop else MonoMotion.fast,
                        label = "tabLabelScale",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { this.selected = isSelected }
                            .monoClickable(
                                shape = CircleShape,
                                pressOverlay = false,
                                scaleOnPress = 0.94f,
                                role = Role.Tab,
                                onClickLabel = tab.label,
                                onClick = { onSelect(tab) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Text(
                            text = tab.label,
                            style = MonoType.button,
                            color = labelColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.graphicsLayer { scaleX = labelScale; scaleY = labelScale },
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "Root Studio Dark", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun RootStudioDarkPreview() {
    Audio8Root(
        state = Audio8UiState(privacyAccepted = true, themeMode = ThemeMode.DARK),
        actions = Audio8Actions(),
    )
}

@Preview(name = "Root Studio Light", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun RootStudioLightPreview() {
    Audio8Root(
        state = Audio8UiState(privacyAccepted = true, themeMode = ThemeMode.LIGHT),
        actions = Audio8Actions(),
    )
}
