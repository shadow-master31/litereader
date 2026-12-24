package app.litereader.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.litereader.ext.ExtensionManager
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

@Composable
fun LiteReaderTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun LiteReaderApp(vm: ReaderViewModel, extVm: ExtensionsViewModel, onPick: () -> Unit) {
    val state = vm.state
    var showReaders by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // First run: nothing installed yet, so go straight to the reader picker.
    LaunchedEffect(Unit) {
        if (ExtensionManager.get(context).installed.isEmpty()) showReaders = true
    }
    if (showReaders) {
        BackHandler { showReaders = false; vm.refreshReaders() }
        ExtensionsScreen(extVm, onClose = { showReaders = false; vm.refreshReaders() })
        return
    }
    BackHandler(enabled = state !is UiState.Home) { vm.close() }

    Surface(Modifier.fillMaxSize()) {
        when (state) {
            is UiState.Home -> HomeScreen(vm, onPick) { showReaders = true }
            is UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(state.name ?: "Opening…")
                }
            }
            is UiState.Password -> {
                HomeScreen(vm, onPick) { showReaders = true }
                PasswordDialog(
                    wrong = state.wrong,
                    onSubmit = { vm.open(state.uri, password = it) },
                    onCancel = { vm.close() },
                )
            }
            is UiState.Error -> Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Can't open this file", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(24.dp))
                Button(onClick = { vm.close() }) { Text("Back") }
            }
            is UiState.NeedsReader -> Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Reader needed", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "No installed reader can open .${state.extension} files. Install one from the readers list.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(24.dp))
                Button(onClick = { vm.close(); showReaders = true }) { Text("Get readers") }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { vm.close() }) { Text("Back") }
            }
            is UiState.Reader -> ReaderScreen(vm, state)
        }
    }
}

@Composable
private fun HomeScreen(vm: ReaderViewModel, onPick: () -> Unit, onReaders: () -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("LiteReader", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "Read-only. No ads, no account, no tracking.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onPick, modifier = Modifier.fillMaxWidth()) { Text("Open a file") }
        Spacer(Modifier.height(8.dp))
        val formats = vm.readerFormats
        Text(
            if (formats.isEmpty()) "No readers installed yet."
            else "Formats: " + formats.joinToString(", ") { it.uppercase() },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onReaders, modifier = Modifier.fillMaxWidth()) { Text("Readers") }
        Spacer(Modifier.height(24.dp))

        if (vm.recents.isNotEmpty()) {
            Text("Recent", style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.fillMaxSize()) {
                items(vm.recents, key = { it.uri }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.openRecent(item) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "Page ${item.page + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { vm.removeRecent(item) }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove from recent")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PasswordDialog(wrong: Boolean, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Password required") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                isError = wrong,
                label = { Text(if (wrong) "Wrong password, try again" else "Password") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
        },
        confirmButton = { TextButton(onClick = { onSubmit(text) }) { Text("Open") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun ReaderScreen(vm: ReaderViewModel, s: UiState.Reader) {
    // A new version means a new set of pages (just opened, or re-flowed): start fresh.
    key(s.version) { ReaderBody(vm, s) }
}

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
private fun ReaderBody(vm: ReaderViewModel, s: UiState.Reader) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = s.startPage)
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableFloatStateOf(1f) }
    var showJump by remember { mutableStateOf(false) }
    val current = listState.firstVisibleItemIndex

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .debounce(600)
            .collect { vm.savePage(it) }
    }
    DisposableEffect(Unit) {
        onDispose { vm.savePage(listState.firstVisibleItemIndex) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            s.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "Page ${current + 1} / ${s.pageCount}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.clickable { showJump = true },
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { vm.close() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (s.reflowable) {
                        val progress = current.toFloat() / s.pageCount.coerceAtLeast(1)
                        TextButton(onClick = { vm.changeFont(-1f, progress) }) { Text("A−") }
                        TextButton(onClick = { vm.changeFont(1f, progress) }) { Text("A+") }
                    }
                    TextButton(onClick = { vm.toggleInvert() }) { Text(if (vm.invert) "Light" else "Dark") }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .background(Color(0xFF8A8A8A))
        ) {
            val density = LocalDensity.current
            val contentWidth = maxWidth * zoom
            val contentWidthPx = with(density) { contentWidth.roundToPx() }
            val hScroll = rememberScrollState()

            Box(
                Modifier
                    .fillMaxSize()
                    .pinchZoom { factor -> zoom = (zoom * factor).coerceIn(1f, MAX_ZOOM) }
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { zoom = if (zoom > 1.01f) 1f else 2f })
                    }
                    .horizontalScroll(hScroll)
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.width(contentWidth).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    items(s.pageCount, key = { it }) { index ->
                        PageItem(
                            index = index,
                            aspect = s.aspects.getOrElse(index) { 1.414f },
                            widthPx = contentWidthPx,
                            version = s.version,
                            invert = vm.invert,
                            vm = vm,
                        )
                    }
                }
            }
        }
    }

    if (showJump) {
        JumpDialog(
            pageCount = s.pageCount,
            onJump = { page ->
                showJump = false
                scope.launch { listState.scrollToItem((page - 1).coerceIn(0, s.pageCount - 1)) }
            },
            onCancel = { showJump = false },
        )
    }
}

@Composable
private fun PageItem(
    index: Int,
    aspect: Float,
    widthPx: Int,
    version: Int,
    invert: Boolean,
    vm: ReaderViewModel,
) {
    // Render in 128 px steps and cap the size so a zoomed page cannot exhaust memory.
    val target = ((widthPx.coerceAtMost(MAX_RENDER_PX) / 128) * 128).coerceAtLeast(256)
    var bitmap by remember(index, version) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(index, version, target) {
        // Short delay: during a fast fling this effect is cancelled before it renders anything.
        delay(if (bitmap == null) 30 else 150)
        vm.renderPage(index, target, version)?.let { bitmap = it }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f / aspect.coerceAtLeast(0.1f))
            .background(Color.White)
    ) {
        bitmap?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "Page ${index + 1}",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                colorFilter = if (invert) ColorFilter.colorMatrix(INVERT) else null,
            )
        }
    }
}

@Composable
private fun JumpDialog(pageCount: Int, onJump: (Int) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Go to page (1–$pageCount)") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(6) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(onClick = { text.toIntOrNull()?.let(onJump) ?: onCancel() }) { Text("Go") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/**
 * Two-finger pinch only. Single-finger drags are left alone so vertical scrolling and
 * horizontal panning keep working. Runs on the Initial pass so the list does not scroll
 * while the user is pinching.
 */
private fun Modifier.pinchZoom(onZoom: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.size >= 2) {
                val factor = event.calculateZoom()
                if (factor != 1f) {
                    onZoom(factor)
                    event.changes.forEach { it.consume() }
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

private const val MAX_ZOOM = 3f
private const val MAX_RENDER_PX = 2400

private val INVERT = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )
)
