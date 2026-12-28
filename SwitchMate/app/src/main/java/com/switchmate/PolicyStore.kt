package com.switchmate

import android.content.Context
import com.switchmate.model.ActiveSnapshot
import com.switchmate.model.LogEntry
import com.switchmate.model.Policies
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 配置、残留快照与运行日志的本地持久化。 */
object PolicyStore {

    private const val PREFS = "switchmate_prefs"
    private const val KEY_POLICIES = "policies_json"
    private const val KEY_SNAPSHOT = "active_snapshot"
    private const val KEY_LOGS = "logs_json"
    private const val MAX_LOGS = 60

    fun loadPolicies(context: Context): Policies =
        Policies.fromJsonString(prefs(context).getString(KEY_POLICIES, null))

    fun savePolicies(context: Context, policies: Policies) {
        prefs(context).edit().putString(KEY_POLICIES, policies.toJsonString()).apply()
    }

    fun loadSnapshot(context: Context): ActiveSnapshot? =
        ActiveSnapshot.fromJsonString(prefs(context).getString(KEY_SNAPSHOT, null))

    fun saveSnapshot(context: Context, snapshot: ActiveSnapshot?) {
        prefs(context).edit().putString(KEY_SNAPSHOT, snapshot?.toJson()).apply()
    }

    fun loadLogs(context: Context): List<LogEntry> = runCatching {
        val arr = JSONArray(prefs(context).getString(KEY_LOGS, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LogEntry(o.optString("time"), o.optString("text"))
        }
    }.getOrDefault(emptyList())

    fun addLog(context: Context, text: String): List<LogEntry> {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val updated = (loadLogs(context) + LogEntry(time, text)).takeLast(MAX_LOGS)
        val arr = JSONArray().apply {
            updated.forEach { put(JSONObject().put("time", it.time).put("text", it.text)) }
        }
        prefs(context).edit().putString(KEY_LOGS, arr.toString()).apply()
        return updated
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
