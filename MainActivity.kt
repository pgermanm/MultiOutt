package com.multiout.live

import android.app.Activity
import android.content.pm.ActivityInfo
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val vm: AppViewModel = viewModel()
                App(vm)
            }
        }
    }
}

enum class Screen { HOME, LIVE, SETLIST, OUTPUTS }

fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun App(vm: AppViewModel) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    BackHandler(screen != Screen.HOME) { screen = Screen.HOME }
    val activity = LocalContext.current as Activity
    val view = LocalView.current
    DisposableEffect(screen) {
        activity.requestedOrientation =
            if (screen == Screen.LIVE) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        view.keepScreenOn = screen == Screen.LIVE
        onDispose { view.keepScreenOn = false }
    }
    Surface(Modifier.fillMaxSize(), color = Color(0xFF121212)) {
        when (screen) {
            Screen.HOME -> HomeScreen(vm) { screen = it }
            Screen.LIVE -> LiveScreen(vm) { screen = Screen.HOME }
            Screen.SETLIST -> SetlistScreen(vm) { screen = Screen.HOME }
            Screen.OUTPUTS -> OutputsScreen(vm) { screen = Screen.HOME }
        }
    }
    vm.message?.let {
        AlertDialog(onDismissRequest = { vm.message = null },
            confirmButton = { TextButton(onClick = { vm.message = null }) { Text("OK") } },
            text = { Text(it) })
    }
}

@Composable
fun HomeScreen(vm: AppViewModel, go: (Screen) -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("MultiOut Live", fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text("${vm.songs.size} canciones en el setlist", color = Color.Gray)
        Button({ go(Screen.LIVE) }, Modifier.fillMaxWidth().height(72.dp)) { Text("Live Mode", fontSize = 22.sp) }
        Button({ go(Screen.SETLIST) }, Modifier.fillMaxWidth().height(60.dp)) { Text("Armado de Setlist", fontSize = 18.sp) }
        Button({ go(Screen.OUTPUTS) }, Modifier.fillMaxWidth().height(60.dp)) { Text("Salidas de audio", fontSize = 18.sp) }
    }
}

// ---------------- Lista reordenable (arrastrar desde ☰) ----------------
@Composable
fun ReorderableSongList(
    songs: List<Song>, itemHeight: Dp, modifier: Modifier = Modifier,
    onMove: (Int, Int) -> Unit, row: @Composable (Int, Song, Modifier) -> Unit
) {
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val hPx = with(LocalDensity.current) { itemHeight.toPx() }
    val size by rememberUpdatedState(songs.size)
    val moveCb by rememberUpdatedState(onMove)
    LazyColumn(modifier) {
        itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
            val idx by rememberUpdatedState(index)
            val dragging = draggingId == song.id
            val handle = Modifier.pointerInput(song.id) {
                detectDragGestures(
                    onDragStart = { draggingId = song.id; dragY = 0f },
                    onDragEnd = { draggingId = null; dragY = 0f },
                    onDragCancel = { draggingId = null; dragY = 0f },
                    onDrag = { change, amount ->
                        change.consume()
                        dragY += amount.y
                        if (dragY > hPx / 2 && idx < size - 1) { moveCb(idx, idx + 1); dragY -= hPx }
                        else if (dragY < -hPx / 2 && idx > 0) { moveCb(idx, idx - 1); dragY += hPx }
                    })
            }
            Box(Modifier.fillMaxWidth().height(itemHeight)
                .zIndex(if (dragging) 1f else 0f)
                .graphicsLayer { translationY = if (dragging) dragY else 0f }) {
                row(index, song, handle)
            }
        }
    }
}

// ---------------- Live Mode ----------------
@Composable
fun LiveScreen(vm: AppViewModel, onBack: () -> Unit) {
    val song = vm.songs.find { it.id == vm.currentId }
    val playing = vm.state == PlaybackEngine.State.PLAYING
    val paused = vm.state == PlaybackEngine.State.PAUSED
    Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Cuarto izquierdo: setlist
        Column(Modifier.weight(1f).fillMaxHeight()) {
            TextButton(onBack) { Text("← Menú") }
            ReorderableSongList(vm.songs, 56.dp, Modifier.weight(1f), onMove = vm::move) { i, s, handle ->
                val cur = s.id == vm.currentId
                Row(Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                    .background(if (cur) Color(0xFF37474F) else Color.Transparent)
                    .clickable(enabled = !playing) { vm.select(s.id) }
                    .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("☰", handle.padding(end = 8.dp).padding(vertical = 10.dp), fontSize = 18.sp)
                    Text("${i + 1}. ${s.name}", maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontSize = 14.sp, fontWeight = if (cur) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        // Tres cuartos derechos
        Column(Modifier.weight(3f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val name = song?.name ?: "—"
            Text(name, fontSize = if (name.length <= 14) 64.sp else if (name.length <= 28) 48.sp else 34.sp,
                lineHeight = 66.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${fmt(vm.positionMs)} / ${fmt(vm.durationMs)}", fontSize = 24.sp, color = Color.LightGray)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Button(vm::togglePause, Modifier.height(64.dp).width(190.dp), enabled = playing || paused) {
                    Text(if (paused) "▶ Reanudar" else "⏸ Pausa", fontSize = 20.sp)
                }
                Button(vm::next, Modifier.height(64.dp).width(190.dp)) { Text("Siguiente ⏭", fontSize = 20.sp) }
            }
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(vm::stop, Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White)) {
                    Text("Stop", fontSize = 44.sp, fontWeight = FontWeight.Bold)
                }
                Button(vm::start, Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32), contentColor = Color.White)) {
                    Text("Start", fontSize = 44.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// ---------------- Armado de Setlist ----------------
fun fileName(ctx: android.content.Context, uri: String?): String =
    if (uri == null) "— sin asignar —"
    else DocumentFile.fromSingleUri(ctx, Uri.parse(uri))?.name ?: "(archivo)"

@Composable
fun SetlistScreen(vm: AppViewModel, onBack: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) vm.importTree(it) }
    var editing by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text("←") }
            Text("Armado de Setlist", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Button({ picker.launch(null) }) { Text("+ Carpeta") }
        }
        Text("Elegí la carpeta de una canción (o una carpeta con varias subcarpetas). El nombre de la carpeta será el de la canción. Mantené y arrastrá ☰ para ordenar.",
            fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 8.dp))
        ReorderableSongList(vm.songs, 68.dp, Modifier.weight(1f), onMove = vm::move) { i, s, handle ->
            Row(Modifier.fillMaxSize().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1E1E1E)).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("☰", handle.padding(end = 12.dp).padding(vertical = 12.dp), fontSize = 22.sp)
                Column(Modifier.weight(1f)) {
                    Text("${i + 1}. ${s.name}", fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val n = listOfNotNull(s.stereo, s.mono1, s.mono2).size
                    Text(if (n == 3) "Stereo + 2 mono" else "⚠ $n de 3 archivos", fontSize = 12.sp,
                        color = if (n == 3) Color.Gray else Color(0xFFFFB300))
                }
                TextButton({ editing = s.id }) { Text("Editar") }
                TextButton({ vm.delete(s.id) }) { Text("✕") }
            }
        }
    }
    editing?.let { id -> vm.songs.find { it.id == id }?.let { EditSongDialog(vm, it) { editing = null } } }
}

@Composable
fun EditSongDialog(vm: AppViewModel, song: Song, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember(song.id) { mutableStateOf(song.name) }
    var pending by remember { mutableStateOf<Slot?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val s = pending; if (uri != null && s != null) vm.setFile(song.id, s, uri)
    }
    AlertDialog(onDismissRequest = onClose,
        confirmButton = { TextButton({ vm.rename(song.id, name); onClose() }) { Text("Guardar") } },
        dismissButton = { TextButton(onClose) { Text("Cancelar") } },
        title = { Text("Editar canción") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true)
                Slot.values().forEach { slot ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(slot.label, fontSize = 12.sp, color = Color.Gray)
                            Text(fileName(ctx, song.uri(slot)), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton({ pending = slot; picker.launch(arrayOf("audio/*")) }) { Text("Cambiar") }
                    }
                }
            }
        })
}

// ---------------- Salidas ----------------
@Composable
fun OutputsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val eff = vm.effective()
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text("←") }
            Text("Salidas de audio", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(vm::setAuto) { Text(if (vm.outputs.auto) "Automático ✓" else "Automático") }
        }
        Text("Dispositivos detectados: ${vm.devices.size}. Conectá o desconectá una interfaz y la lista se actualiza sola.",
            fontSize = 12.sp, color = Color.Gray)
        Slot.values().forEach { slot ->
            val ref = eff[slot]
            val dev = ref?.let { AudioRouting.resolve(it, vm.devices) }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (slot == Slot.STEREO) "Track Stereo" else "Track ${slot.label}", fontWeight = FontWeight.Bold)
                    Dropdown(
                        current = when { ref == null -> "Predeterminada del sistema"; dev == null -> "${ref.name} (no conectado)"; else -> AudioRouting.label(dev) },
                        options = listOf<AudioDeviceInfo?>(null) + vm.devices,
                        text = { it?.let(AudioRouting::label) ?: "Predeterminada del sistema" }
                    ) { vm.setOutput(slot, it, 0) }
                    if (dev != null && AudioRouting.isUsb(dev) && AudioRouting.maxChannels(dev) >= 2) {
                        val max = AudioRouting.maxChannels(dev)
                        val width = if (slot == Slot.STEREO) 2 else 1
                        Dropdown(
                            current = if (width == 2) "Canales ${ref.channel + 1}-${ref.channel + 2}" else "Canal ${ref.channel + 1}",
                            options = (0..(max - width)).toList(),
                            text = { if (width == 2) "Canales ${it + 1}-${it + 2}" else "Canal ${it + 1}" }
                        ) { vm.setOutput(slot, dev, it) }
                    }
                }
            }
        }
    }
}

@Composable
fun <T> Dropdown(current: String, options: List<T>, text: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) {
            Text(current, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text("▾")
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(text(o)) }, onClick = { open = false; onPick(o) }) }
        }
    }
}
