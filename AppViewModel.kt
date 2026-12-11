package com.multiout.live

import android.app.Application
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val store = Store(ctx)
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val engine = PlaybackEngine(ctx)

    var songs by mutableStateOf(store.loadSongs()); private set
    var currentId by mutableStateOf<String?>(songs.firstOrNull()?.id); private set
    var state by mutableStateOf(PlaybackEngine.State.IDLE); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    var devices by mutableStateOf<List<AudioDeviceInfo>>(emptyList()); private set
    var outputs by mutableStateOf(store.loadOutputs()); private set
    var message by mutableStateOf<String?>(null)

    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = refreshDevices()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = refreshDevices()
    }

    init {
        refreshDevices()
        am.registerAudioDeviceCallback(deviceCb, Handler(Looper.getMainLooper()))
        engine.onError = { message = it }
        engine.onFinished = {
            positionMs = 0; state = PlaybackEngine.State.IDLE
            val i = songs.indexOfFirst { it.id == currentId }
            if (i >= 0 && i + 1 < songs.size) select(songs[i + 1].id)
        }
        currentId?.let { loadDuration(it) }
        viewModelScope.launch {
            while (true) {
                delay(100)
                if (state == PlaybackEngine.State.PLAYING) {
                    val p = engine.positionMs()
                    positionMs = if (durationMs > 0) minOf(p, durationMs) else p
                }
            }
        }
    }

    override fun onCleared() { am.unregisterAudioDeviceCallback(deviceCb); engine.stop() }

    private fun refreshDevices() { devices = AudioRouting.outputs(am) }

    // ---------- Salidas ----------
    fun effective(): Map<Slot, DeviceRef?> = if (outputs.auto) AudioRouting.autoAssign(devices) else outputs.manual

    fun setAuto() { outputs = OutputConfig(true); store.saveOutputs(outputs) }

    fun setOutput(slot: Slot, dev: AudioDeviceInfo?, channel: Int) {
        val m = effective().toMutableMap()
        m[slot] = dev?.let { AudioRouting.ref(it, channel) }
        outputs = OutputConfig(false, m); store.saveOutputs(outputs)
    }

    private fun routeFor(slot: Slot): Route {
        val r = effective()[slot]
        return Route(r?.let { AudioRouting.resolve(it, devices) }, r?.channel ?: 0)
    }

    // ---------- Setlist ----------
    private fun commit(l: List<Song>) { songs = l; store.saveSongs(l) }

    fun importTree(uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { SongImporter.importTree(ctx, uri) }
            if (found.isEmpty()) message = "No se encontraron archivos de audio en esa carpeta."
            else { commit(songs + found); if (currentId == null) select(found.first().id) }
        }
    }

    fun move(from: Int, to: Int) {
        if (from == to || from !in songs.indices || to !in songs.indices) return
        val l = songs.toMutableList(); l.add(to, l.removeAt(from)); commit(l)
    }

    fun rename(id: String, name: String) { if (name.isNotBlank()) commit(songs.map { if (it.id == id) it.copy(name = name.trim()) else it }) }

    fun setFile(id: String, slot: Slot, uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        commit(songs.map { if (it.id == id) it.withUri(slot, uri.toString()) else it })
        if (id == currentId) loadDuration(id)
    }

    fun delete(id: String) {
        val i = songs.indexOfFirst { it.id == id }
        if (id == currentId) {
            val n = songs.getOrNull(i + 1) ?: songs.getOrNull(i - 1)
            commit(songs.filterNot { it.id == id })
            if (n != null) select(n.id) else { engine.stop(); state = PlaybackEngine.State.IDLE; currentId = null; durationMs = 0; positionMs = 0 }
        } else commit(songs.filterNot { it.id == id })
    }

    // ---------- Live ----------
    fun select(id: String) {
        engine.stop(); state = PlaybackEngine.State.IDLE
        currentId = id; positionMs = 0; durationMs = 0
        loadDuration(id)
    }

    private fun loadDuration(id: String) {
        val song = songs.find { it.id == id } ?: return
        viewModelScope.launch {
            val d = withContext(Dispatchers.IO) {
                Slot.values().mapNotNull { song.uri(it) }.maxOfOrNull { AudioInfo.probe(ctx, Uri.parse(it))?.durationMs ?: 0L } ?: 0L
            }
            if (currentId == id) durationMs = d
        }
    }

    fun start() {
        when (state) {
            PlaybackEngine.State.PAUSED -> { engine.resume(); state = engine.state }
            PlaybackEngine.State.IDLE -> {
                val song = songs.find { it.id == currentId } ?: return
                val src = Slot.values().mapNotNull { s -> song.uri(s)?.let { PlaybackEngine.Source(Uri.parse(it), routeFor(s)) } }
                if (src.isEmpty()) { message = "Esta canción no tiene archivos asignados."; return }
                positionMs = 0
                engine.play(src); state = engine.state
            }
            else -> {}
        }
    }

    fun togglePause() {
        when (state) {
            PlaybackEngine.State.PLAYING -> engine.pause()
            PlaybackEngine.State.PAUSED -> engine.resume()
            else -> {}
        }
        state = engine.state
    }

    fun stop() { engine.stop(); state = PlaybackEngine.State.IDLE; positionMs = 0 }

    fun next() {
        val i = songs.indexOfFirst { it.id == currentId }
        if (i >= 0 && i + 1 < songs.size) select(songs[i + 1].id)
    }
}
