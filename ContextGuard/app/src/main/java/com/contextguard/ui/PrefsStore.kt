package com.contextguard.ui

import android.content.Context

/** 配置界面本地缓存；真正的生效通道是 ConfigBus（system_server 内另存一份）。 */
object PrefsStore {
    private const val NAME = "contextguard_prefs"
    private const val KEY_POLICIES = "policies_json"

    fun load(context: Context): String? =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(KEY_POLICIES, null)

    fun save(context: Context, json: String) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_POLICIES, json)
            .apply()
    }
}
