package com.atlas.app.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.atlas.app.data.ChapterData
import com.atlas.app.tts.TtsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ReaderScreen(
    novelTitle: String,
    chapters: List<ChapterData>,
    totalChapters: Int,
    initialChapterId: Int,
    initialScroll: Int,
    onBack: () -> Unit,
    onLoadNextChapter: () -> Unit,
    onLoadPreviousChapter: () -> Unit,
    onRefresh: (Int) -> Unit,
    onSaveProgress: (Int, Int) -> Unit
) {
    // --- TEXT SETTINGS ---
    val fontSize = 14.sp
    val lineHeight = 20.sp
    val paragraphPadding = 8.dp
    // ---------------------

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // --- TTS STATE ---
    var isEngineShutdown by remember { mutableStateOf(true) }
    var isTtsPlaying by remember { mutableStateOf(false) }
    var activeTtsChapterId by remember { mutableIntStateOf(initialChapterId) }
    var activeTtsParagraphIndex by remember { mutableIntStateOf(0) }
    var pausedLocation by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var ttsOperationJob by remember { mutableStateOf<Job?>(null) }
    var isWaitingForChapter by remember { mutableStateOf(false) }
    var ttsGenerationCounter by remember { mutableIntStateOf(0) }
    val paragraphPositions = remember { mutableMapOf<Pair<Int, Int>, Pair<Float, Int>>() }

    val currentChaptersRef by rememberUpdatedState(chapters)
    val uniqueChapters = chapters.distinctBy { it.id }

    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val statusBarPx = with(density) { statusBarHeight.toPx() }
    val bottomBarHeight = 52.dp
    val bottomBarPx = with(density) { bottomBarHeight.toPx() }

    // --- OPTIMIZED INITIALIZATION ---
    val ttsManager = remember(isEngineShutdown) {
        if (isEngineShutdown) {
            null
        } else {
            TtsManager(context, onSpeechDone = {
                scope.launch {
                    val currentChapIndex =
                        currentChaptersRef.indexOfFirst { it.id == activeTtsChapterId }

                    if (currentChapIndex != -1) {
                        val currentBody = currentChaptersRef[currentChapIndex].body
                        val paragraphs = currentBody.split("\n").filter { it.isNotBlank() }

                        if (activeTtsParagraphIndex < paragraphs.lastIndex) {
                            activeTtsParagraphIndex++
                        } else {
                            // Auto-Advance Chapter
                            if (currentChapIndex < currentChaptersRef.lastIndex) {
                                val nextChap = currentChaptersRef[currentChapIndex + 1]
                                activeTtsChapterId = nextChap.id
                                activeTtsParagraphIndex = 0
                            } else {
                                isTtsPlaying = false
                            }
                        }
                    }
                }
            })
        }
    }

    DisposableEffect(ttsManager) {
        onDispose {
            ttsManager?.shutdown()
            pausedLocation = null
            ttsOperationJob?.cancel()
        }
    }

    val listState = rememberLazyListState()

    // --- AUTO SCROLL ---
    LaunchedEffect(activeTtsChapterId, activeTtsParagraphIndex, isTtsPlaying, isWaitingForChapter, uniqueChapters.size) {
        if (isTtsPlaying && !isWaitingForChapter) {
            var attempt = 0
            while (attempt < 100) {
                val positionData = paragraphPositions[activeTtsChapterId to activeTtsParagraphIndex]

                if (positionData != null) {
                    val (currentY, height) = positionData

                    val viewportHeight = listState.layoutInfo.viewportSize.height.toFloat()
                    val effectiveViewportBottom = viewportHeight - bottomBarPx

                    val isTopCutoff = currentY < statusBarPx
                    val isBottomCutoff = (currentY + height) > effectiveViewportBottom

                    val targetY = statusBarPx + with(density) { 10.dp.toPx() }

                    if (isTopCutoff || isBottomCutoff) {
                        val distanceToMove = currentY - targetY
                        try {
                            listState.scrollBy(distanceToMove)
                        } catch (_: Exception) { }
                    }
                    break
                } else {
                    if (attempt % 5 == 0) {
                        val chapterIndex = uniqueChapters.indexOfFirst { it.id == activeTtsChapterId }
                        if (chapterIndex != -1) {
                            listState.scrollToItem(chapterIndex)
                        }
                    }
                }
                delay(30)
                attempt++
            }
        }
    }

    // ---TTS PLAYBACK ---
    LaunchedEffect(activeTtsChapterId, activeTtsParagraphIndex, isTtsPlaying, ttsManager, ttsGenerationCounter) {
        ttsOperationJob?.cancel()

        if (isTtsPlaying && ttsManager != null) {
            val currentGeneration = ttsGenerationCounter
            ttsOperationJob = launch {
                // Wait for TTS engine to be ready
                while (!ttsManager.isReady()) {
                    delay(100)
                    if (currentGeneration != ttsGenerationCounter) return@launch // Stale operation
                }

                // Wait for the chapter to be loaded
                isWaitingForChapter = true
                var waitAttempts = 0
                while (waitAttempts < 50) { // 5 seconds max wait
                    if (currentGeneration != ttsGenerationCounter) {
                        isWaitingForChapter = false
                        return@launch // Stale operation
                    }

                    val chapter = currentChaptersRef.find { it.id == activeTtsChapterId }
                    if (chapter != null && chapter.body.isNotBlank()) {
                        isWaitingForChapter = false

                        val paragraphs = chapter.body.split("\n").filter { it.isNotBlank() }
                        if (activeTtsParagraphIndex in paragraphs.indices) {
                            if (currentGeneration == ttsGenerationCounter) {
                                ttsManager.speak(paragraphs[activeTtsParagraphIndex])
                            }
                        }
                        break
                    }
                    delay(100)
                    waitAttempts++
                }

                // If chapter never loaded, stop playing
                if (waitAttempts >= 50) {
                    isWaitingForChapter = false
                    if (currentGeneration == ttsGenerationCounter) {
                        isTtsPlaying = false
                    }
                }
            }
        } else {
            isWaitingForChapter = false
            ttsManager?.pause()
            if (!isEngineShutdown && activeTtsChapterId != 0) {
                pausedLocation = activeTtsChapterId to activeTtsParagraphIndex
            }
        }
    }

    var isTopBarVisible by remember { mutableStateOf(false) }
    var isPillBarVisible by remember { mutableStateOf(true) }

    var shouldShowSpinner by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(100)
        shouldShowSpinner = true
    }

    var initialScrollDone by remember { mutableStateOf(false) }

    val currentChaptersState = rememberUpdatedState(uniqueChapters)
    val currentSaveLambda = rememberUpdatedState(onSaveProgress)

    var currentChapterId by remember { mutableIntStateOf(initialChapterId) }
    var currentOffset by remember { mutableIntStateOf(initialScroll) }

    val currentVisibleChapter by remember(uniqueChapters) {
        derivedStateOf {
            val index = listState.firstVisibleItemIndex
            if (index in uniqueChapters.indices) uniqueChapters[index] else null
        }
    }

    // Restore Position
    LaunchedEffect(uniqueChapters.size) {
        if (!initialScrollDone && uniqueChapters.isNotEmpty()) {
            val startIndex = uniqueChapters.indexOfFirst { it.id == initialChapterId }
            if (startIndex >= 0) {
                listState.scrollToItem(startIndex, initialScroll)
                initialScrollDone = true
            }
        }
    }

    // Infinite Scroll
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo }.collectLatest { layoutInfo ->
            if (layoutInfo.totalItemsCount == 0) return@collectLatest
            val firstVisibleIndex = layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: 0
            val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0

            if (firstVisibleIndex == 0) {
                val firstOffset = layoutInfo.visibleItemsInfo.firstOrNull()?.offset ?: 0
                if (firstOffset > -50) onLoadPreviousChapter()
            }
            if (lastVisibleIndex >= layoutInfo.totalItemsCount - 1) {
                onLoadNextChapter()
            }
        }
    }

    // Tracking Logic
    LaunchedEffect(listState) {
        snapshotFlow {
            Pair(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }.collectLatest { (index, offset) ->
            val chaptersList = currentChaptersState.value
            if (index in chaptersList.indices) {
                val chapter = chaptersList[index]
                currentChapterId = chapter.id
                currentOffset = offset
            }
        }
    }

    // Saving Logic
    LaunchedEffect(currentChapterId, currentOffset) {
        delay(200)
        currentSaveLambda.value(currentChapterId, currentOffset)
    }

    DisposableEffect(Unit) {
        onDispose {
            currentSaveLambda.value(currentChapterId, currentOffset)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0.dp),
        bottomBar = {
            Column {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                )
                BottomAppBar(
                    modifier = Modifier.height(52.dp),
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = currentVisibleChapter?.title ?: "",
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(20.dp))

                        if (currentVisibleChapter != null) {
                            Text(text = "${currentVisibleChapter!!.id}/$totalChapters", fontSize = 10.sp)
                        }
                    }
                }
            }
        }) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        isPillBarVisible = !isPillBarVisible
                    },
                    onLongClick = {
                        isTopBarVisible = !isTopBarVisible
                    }
                )
        ) {

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                if (uniqueChapters.isEmpty()) {
                    if (shouldShowSpinner) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = innerPadding.calculateTopPadding() + statusBarHeight + 10.dp,
                            bottom = innerPadding.calculateBottomPadding()
                        )
                    ) {
                        itemsIndexed(
                            items = uniqueChapters,
                            key = { _, item -> item.id }
                        ) { index, chapter ->
                            Column(
                                modifier = Modifier
                                    .padding(horizontal = 20.dp)
                                    .padding(vertical = paragraphPadding)
                            ) {
                                val paragraphs = remember(chapter.body) {
                                    chapter.body.split("\n").filter { it.isNotBlank() }
                                }

                                paragraphs.forEachIndexed { i, paragraph ->
                                    val bottomPadding =
                                        if (i == paragraphs.lastIndex) 0.dp else paragraphPadding

                                    val isActiveParagraph = (isTtsPlaying || isPillBarVisible)
                                            && !isEngineShutdown &&
                                            chapter.id == activeTtsChapterId &&
                                            i == activeTtsParagraphIndex

                                    val textColor = if (isActiveParagraph && isTtsPlaying && !isWaitingForChapter)
                                        MaterialTheme.colorScheme.primary
                                    else if (isActiveParagraph)
                                        MaterialTheme.colorScheme.secondary
                                    else
                                        MaterialTheme.colorScheme.onBackground

                                    Text(
                                        text = paragraph.trim(),
                                        fontSize = fontSize,
                                        lineHeight = lineHeight,
                                        fontFamily = FontFamily.SansSerif,
                                        color = textColor,
                                        modifier = Modifier
                                            .padding(bottom = bottomPadding)
                                            .onGloballyPositioned { coordinates ->
                                                paragraphPositions[chapter.id to i] =
                                                    coordinates.positionInRoot().y to coordinates.size.height
                                            }
                                    )
                                }

                                if (index < uniqueChapters.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier
                                            .padding(top = 20.dp, bottom = 4.dp)
                                            .fillMaxWidth(),
                                        thickness = 1.dp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                                    )
                                }
                            }
                        }
                        item {
                            Spacer(modifier = Modifier.fillParentMaxHeight(0.975f))
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(statusBarHeight)
                    .background(MaterialTheme.colorScheme.background)
                    .zIndex(1f)
            )

            AnimatedVisibility(
                visible = isTopBarVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(2f)
            ) {
                CenterAlignedTopAppBar(
                    title = { Text(novelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        IconButton(onClick = { currentVisibleChapter?.let { onRefresh(it.id) } }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                        IconButton(onClick = { /* Menu Action */ }) {
                            Icon(Icons.Default.Download, contentDescription = "Download")
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
            }

            AnimatedVisibility(
                visible = isPillBarVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = innerPadding.calculateBottomPadding() + 20.dp)
                    .zIndex(2f)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                    tonalElevation = 8.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.height(52.dp)
                ) {
                    Crossfade(
                        targetState = isTopBarVisible,
                        label = "ControlsCrossfade"
                    ) { showMenuTools ->

                        Row(
                            modifier = Modifier.padding(horizontal = 0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(0.dp)
                        ) {
                            if (!showMenuTools) {
                                // PREV CHAPTER
                                IconButton(
                                    onClick = {
                                        if (isWaitingForChapter) return@IconButton

                                        ttsOperationJob?.cancel()
                                        ttsGenerationCounter++
                                        val targetPrevId = activeTtsChapterId - 1
                                        if (targetPrevId >= 1) {
                                            activeTtsChapterId = targetPrevId
                                            activeTtsParagraphIndex = 0
                                            paragraphPositions.clear()
                                            if (uniqueChapters.none { it.id == targetPrevId }) {
                                                onLoadPreviousChapter()
                                            }
                                            isEngineShutdown = false
                                            isTtsPlaying = true
                                        } else {
                                            activeTtsParagraphIndex = 0
                                            isEngineShutdown = false
                                            isTtsPlaying = true
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.FastRewind,
                                        contentDescription = "Speak Last Chapter"
                                    )
                                }

                                // PREV PARAGRAPH
                                IconButton(
                                    onClick = {
                                        ttsOperationJob?.cancel()
                                        ttsGenerationCounter++
                                        if (activeTtsParagraphIndex > 0) {
                                            activeTtsParagraphIndex--
                                            isEngineShutdown = false
                                            isTtsPlaying = true
                                        } else {
                                            if (activeTtsChapterId > 1) {
                                                val prevId = activeTtsChapterId - 1
                                                val prevChap = uniqueChapters.find { it.id == prevId }

                                                activeTtsChapterId = prevId
                                                paragraphPositions.clear()

                                                if (prevChap != null) {
                                                    val paragraphs =
                                                        prevChap.body.split("\n").filter { it.isNotBlank() }
                                                    activeTtsParagraphIndex =
                                                        if (paragraphs.isNotEmpty()) paragraphs.lastIndex else 0
                                                } else {
                                                    activeTtsParagraphIndex = 0
                                                    onLoadPreviousChapter()
                                                }
                                                isEngineShutdown = false
                                                isTtsPlaying = true
                                            } else {
                                                activeTtsParagraphIndex = 0
                                                isEngineShutdown = false
                                                isTtsPlaying = true
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.SkipPrevious,
                                        contentDescription = "Speak Last Paragraph"
                                    )
                                }

                                // PLAY / PAUSE
                                IconButton(onClick = {
                                    if (isTtsPlaying) {
                                        ttsOperationJob?.cancel()
                                        isTtsPlaying = false
                                    } else {
                                        if (isEngineShutdown) {
                                            isEngineShutdown = false
                                            val visibleChapId =
                                                currentVisibleChapter?.id ?: activeTtsChapterId
                                            val candidates =
                                                paragraphPositions.filter { (key, _) -> key.first == visibleChapId }

                                            val bestAbove = candidates
                                                .filter { (_, value) -> value.first <= (statusBarPx + with(density) { 10.dp.toPx() }) }
                                                .maxByOrNull { (_, value) -> value.first }

                                            val bestBelow = candidates
                                                .filter { (_, value) -> value.first > (statusBarPx + with(density) { 10.dp.toPx() }) }
                                                .minByOrNull { (_, value) -> value.first }

                                            val smartStart = bestAbove ?: bestBelow

                                            if (smartStart != null) {
                                                activeTtsChapterId = smartStart.key.first
                                                activeTtsParagraphIndex = smartStart.key.second
                                            } else {
                                                activeTtsChapterId = visibleChapId
                                                activeTtsParagraphIndex = 0
                                            }
                                        } else {
                                            val resumeTarget = pausedLocation
                                            if (resumeTarget != null) {
                                                activeTtsChapterId = resumeTarget.first
                                                activeTtsParagraphIndex = resumeTarget.second
                                            } else {
                                                val visibleChapId =
                                                    currentVisibleChapter?.id ?: activeTtsChapterId
                                                val candidates =
                                                    paragraphPositions.filter { (key, _) -> key.first == visibleChapId }
                                                val bestAbove = candidates.filter { (_, value) -> value.first <= (statusBarPx + 10) }
                                                    .maxByOrNull { (_, value) -> value.first }
                                                val bestBelow = candidates.filter { (_, value) -> value.first > (statusBarPx + 10) }
                                                    .minByOrNull { (_, value) -> value.first }
                                                val smartStart = bestAbove ?: bestBelow

                                                if (smartStart != null) {
                                                    activeTtsChapterId = smartStart.key.first
                                                    activeTtsParagraphIndex = smartStart.key.second
                                                } else {
                                                    activeTtsChapterId = visibleChapId
                                                    activeTtsParagraphIndex = 0
                                                }
                                            }
                                        }
                                        isTtsPlaying = true
                                    }
                                }) {
                                    Icon(
                                        if (isTtsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "Play/Pause"
                                    )
                                }

                                // STOP
                                IconButton(onClick = {
                                    ttsOperationJob?.cancel()
                                    isTtsPlaying = false
                                    isEngineShutdown = true
                                }) { Icon(Icons.Default.Stop, contentDescription = "Stop") }

                                // NEXT PARAGRAPH
                                IconButton(
                                    onClick = {
                                        ttsOperationJob?.cancel()
                                        ttsGenerationCounter++
                                        val currentChap = uniqueChapters.find { it.id == activeTtsChapterId }
                                        if (currentChap != null) {
                                            val paragraphs = currentChap.body.split("\n").filter { it.isNotBlank() }

                                            if (activeTtsParagraphIndex < paragraphs.lastIndex) {
                                                activeTtsParagraphIndex++
                                                isEngineShutdown = false
                                                isTtsPlaying = true
                                            } else {
                                                if (activeTtsChapterId < totalChapters) {
                                                    val nextId = activeTtsChapterId + 1

                                                    activeTtsChapterId = nextId
                                                    activeTtsParagraphIndex = 0
                                                    paragraphPositions.clear()

                                                    if (uniqueChapters.none { it.id == activeTtsChapterId }) {
                                                        onLoadNextChapter()
                                                    }
                                                    isEngineShutdown = false
                                                    isTtsPlaying = true
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.SkipNext,
                                        contentDescription = "Speak Next Paragraph"
                                    )
                                }

                                // NEXT CHAPTER
                                IconButton(
                                    onClick = {
                                        if (isWaitingForChapter) return@IconButton

                                        ttsOperationJob?.cancel()
                                        ttsGenerationCounter++
                                        val targetNextId = activeTtsChapterId + 1
                                        if (targetNextId <= totalChapters) {
                                            activeTtsChapterId = targetNextId
                                            activeTtsParagraphIndex = 0
                                            paragraphPositions.clear()

                                            if (uniqueChapters.none { it.id == targetNextId }) {
                                                onLoadNextChapter()
                                            }
                                            isEngineShutdown = false
                                            isTtsPlaying = true
                                        } else {
                                            isTtsPlaying = false
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.FastForward,
                                        contentDescription = "Speak Next Chapter"
                                    )
                                }
                            } else {
                                // Settings Controls
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.FastRewind,
                                        contentDescription = "Last Chapter"
                                    )
                                }
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.FormatPaint,
                                        contentDescription = "Change Theme"
                                    )
                                }
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.Timer,
                                        contentDescription = "Speech Timer"
                                    )
                                }
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.FindReplace,
                                        contentDescription = "Replacement"
                                    )
                                }
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = "Search"
                                    )
                                }
                                IconButton(onClick = { }) {
                                    Icon(
                                        Icons.Default.FastForward,
                                        contentDescription = "Next Chapter"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isWaitingForChapter) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .zIndex(3f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        tonalElevation = 8.dp,
                        shadowElevation = 8.dp
                    ) {
                        Box(modifier = Modifier.padding(16.dp)) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 3.dp
                            )
                        }
                    }
                }
            }
        }
    }
}
