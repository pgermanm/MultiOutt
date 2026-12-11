package com.multiout.live

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Slot(val label: String) { STEREO("Stereo"), MONO1("Mono 1"), MONO2("Mono 2") }

data class Song(val id: String, val name: String, val stereo: String?, val mono1: String?, val mono2: String?) {
    fun uri(slot: Slot): String? = when (slot) { Slot.STEREO -> stereo; Slot.MONO1 -> mono1; Slot.MONO2 -> mono2 }
    fun withUri(slot: Slot, v: String?): Song = when (slot) {
        Slot.STEREO -> copy(stereo = v); Slot.MONO1 -> copy(mono1 = v); Slot.MONO2 -> copy(mono2 = v)
    }
}

/** Referencia a un dispositivo de salida + canal de inicio (0-based) dentro de ese dispositivo. */
data class DeviceRef(val id: Int, val type: Int, val name: String, val channel: Int)

data class OutputConfig(val auto: Boolean = true, val manual: Map<Slot, DeviceRef?> = emptyMap())

private fun JSONObject.optStr(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null

class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("multiout", Context.MODE_PRIVATE)

    fun loadSongs(): List<Song> = try {
        val a = JSONArray(p.getString("songs", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Song(o.getString("id"), o.getString("name"), o.optStr("stereo"), o.optStr("mono1"), o.optStr("mono2"))
        }
    } catch (e: Exception) { emptyList() }

    fun saveSongs(list: List<Song>) {
        val a = JSONArray()
        list.forEach { s ->
            a.put(JSONObject().put("id", s.id).put("name", s.name)
                .put("stereo", s.stereo).put("mono1", s.mono1).put("mono2", s.mono2))
        }
        p.edit().putString("songs", a.toString()).apply()
    }

    fun loadOutputs(): OutputConfig = try {
        val o = JSONObject(p.getString("outputs", "{}"))
        val slots = o.optJSONObject("slots") ?: JSONObject()
        val m = Slot.values().associateWith<Slot, DeviceRef?> { s ->
            val r = slots.optJSONObject(s.name)
            r?.let { DeviceRef(it.getInt("id"), it.getInt("type"), it.getString("name"), it.getInt("channel")) }
        }
        OutputConfig(o.optBoolean("auto", true), m)
    } catch (e: Exception) { OutputConfig() }

    fun saveOutputs(c: OutputConfig) {
        val slots = JSONObject()
        c.manual.forEach { (s, r) ->
            if (r != null) slots.put(s.name, JSONObject().put("id", r.id).put("type", r.type)
                .put("name", r.name).put("channel", r.channel))
        }
        p.edit().putString("outputs", JSONObject().put("auto", c.auto).put("slots", slots).toString()).apply()
    }
}
