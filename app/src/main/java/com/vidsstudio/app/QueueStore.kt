package com.vidsstudio.app

import android.content.Context

/** حالة طابور المشاهد المشتركة بين الشاشة الرئيسية واللوحة العائمة فوق Chrome */
object QueueStore {

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun isActive(ctx: Context) = prefs(ctx).getBoolean("q_active", false)

    fun steps(ctx: Context): List<Step> {
        val p = prefs(ctx)
        val s = p.getInt("q_sec", 30).coerceIn(1, ScenePlanner.MAX_SCENE_SECONDS)
        val c = p.getInt("q_clip2", 30).coerceIn(2, ScenePlanner.MAX_SCENE_SECONDS)
        val text = p.getString("q_text", "") ?: ""
        val scenes = ScenePlanner.parse(text, s)
        val ext = PromptStore.all(ctx).firstOrNull()?.body
            ?: "Continue seamlessly from the previous shot: {مشهد}. Next: {حركة}."
        return ScenePlanner.plan(scenes, c, p.getString("q_style", "") ?: "", ext, ScenePlanner.characterBible(text))
    }

    fun index(ctx: Context) = prefs(ctx).getInt("q_index", 0)

    fun setIndex(ctx: Context, i: Int) = prefs(ctx).edit().putInt("q_index", i).apply()
}
