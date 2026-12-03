package com.vidsstudio.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class PromptTemplate(val title: String, val body: String)

/**
 * حفظ قوالب الأوامر محلياً على الجهاز.
 * في نص القالب يُستبدل {مشهد} بوصف المشهد السابق و {حركة} بما يحدث بعده.
 */
object PromptStore {
    private const val PREFS = "prompts"
    private const val KEY = "templates"

    private val defaults = listOf(
        PromptTemplate(
            "تمديد سلس (نفس اللقطة)",
            "Continue seamlessly from the previous shot: {مشهد}. Same characters, same outfits, same lighting, same color grade and same camera lens. Next: {حركة}. No cuts, no text on screen."
        ),
        PromptTemplate(
            "تمديد بحركة كاميرا",
            "Continuation of the previous clip ({مشهد}). The camera slowly dollies forward while {حركة}. Keep identical style, lighting and character appearance. Cinematic, 24fps."
        ),
        PromptTemplate(
            "انتقال لمشهد جديد",
            "Following the previous scene ({مشهد}), smooth transition to: {حركة}. Keep the same visual style and main character consistent."
        ),
        PromptTemplate(
            "لقطة قريبة للمتابعة",
            "Close-up continuation of the same moment: {مشهد}. {حركة}. Shallow depth of field, same lighting and colors as before."
        ),
        PromptTemplate(
            "نهاية المقطع",
            "Final shot continuing from: {مشهد}. {حركة}. The camera slowly pulls back and the scene gently fades. Same style as previous clips."
        )
    )

    fun all(ctx: Context): MutableList<PromptTemplate> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return defaults.toMutableList()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) {
                val o = arr.getJSONObject(it)
                PromptTemplate(o.getString("t"), o.getString("b"))
            }
        } catch (e: Exception) {
            defaults.toMutableList()
        }
    }

    fun save(ctx: Context, list: List<PromptTemplate>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.title).put("b", it.body)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun fill(template: String, scene: String, action: String): String =
        template.replace("{مشهد}", scene.ifBlank { "the previous scene" })
            .replace("{حركة}", action.ifBlank { "the action continues naturally" })
}
