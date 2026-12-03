package com.vidsstudio.app

import kotlin.math.ceil
import kotlin.math.min

/** مشهد واحد بعد التحليل */
data class Scene(val number: Int, val text: String, val seconds: Int)

/** خطوة واحدة في الطابور = مقطع واحد يُولَّد في Vids */
data class Step(
    val scene: Scene,
    val part: Int,
    val partsCount: Int,
    val seconds: Int,
    val prompt: String
) {
    /** جزء تالٍ من نفس المشهد → يُنشأ في Vids عبر «إطالة المدة» */
    val isExtension get() = part > 1

    /** اسم الملف عند تنزيل هذا المقطع، يضمن الترتيب عند الدمج */
    fun fileName(ext: String = "mp4") =
        "scene_%02d_part_%d.%s".format(scene.number, part, ext)

    fun label() =
        "مشهد ${scene.number}" + (if (partsCount > 1) " • جزء $part/$partsCount" else "") + " • ${seconds}ث"
}

object ScenePlanner {
    const val MAX_SCENE_SECONDS = 30

    // "مشهد 1:" ، "المشهد الأول" ، "Scene 2 -" ، "1." ، "1)" ، "#3"
    private val header = Regex(
        """^\s*(?:\*\*)?\s*(?:(?:ال)?مشهد|scene|shot|لقطة)\s*(?:رقم\s*)?([0-9٠-٩]+|الأول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع|العاشر)?\s*(?:\*\*)?\s*[:：\-–—.)]?\s*(.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val numbered = Regex("""^\s*(?:#\s*)?([0-9٠-٩]{1,2})\s*[.)\-–:]\s+(.*)$""")
    private val duration = Regex(
        """\(?\s*([0-9٠-٩]{1,3})\s*(?:ثانية|ثواني|ثوان|ث|seconds?|secs?|s)(?![A-Za-z\u0600-\u06FF])\s*\)?""",
        RegexOption.IGNORE_CASE
    )

    /** تحليل نص فيه عدة مشاهد. إن لم توجد عناوين، تُعتبر كل فقرة مشهداً. */
    private fun isHeader(line: String): Boolean {
        val l = line.trim()
        return header.matchEntire(l)?.groupValues?.get(1)?.isNotEmpty() == true || numbered.matchEntire(l) != null
    }

    /**
     * النص الذي يسبق «مشهد 1» (عنوان، الشخصيات، المكان، الأسلوب) = «مرجع الشخصيات»
     * ويُضاف إلى كل مشهد حتى تبقى الشخصيات نفسها في كل المقاطع.
     */
    fun characterBible(text: String): String {
        val lines = text.lines()
        val first = lines.indexOfFirst { isHeader(it) }
        if (first <= 0) return ""
        return lines.subList(0, first).map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    fun parse(fullText: String, defaultSeconds: Int): List<Scene> {
        // إزالة المقدّمة (مرجع الشخصيات) قبل التقسيم
        val all = fullText.lines()
        val first = all.indexOfFirst { isHeader(it) }
        val text = if (first > 0) all.subList(first, all.size).joinToString("\n") else fullText

        val blocks = mutableListOf<StringBuilder>()
        var current: StringBuilder? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) {
                if (current != null && current.isNotEmpty()) current.append('\n')
                continue
            }
            // "لقطة قريبة..." بدون رقم ليست عنواناً لمشهد جديد
            val h = header.matchEntire(line)?.takeIf { it.groupValues[1].isNotEmpty() }
                ?: numbered.matchEntire(line)
            if (h != null) {
                current = StringBuilder(h.groupValues.last().trim())
                blocks.add(current)
            } else if (current == null) {
                current = StringBuilder(line); blocks.add(current)
            } else {
                if (current.isNotEmpty() && current.last() != '\n') current.append(' ')
                current.append(line)
            }
        }
        // بدون عناوين: التقسيم حسب الفقرات
        val pieces = if (blocks.size <= 1)
            text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        else blocks.map { it.toString().trim() }.filter { it.isNotEmpty() }

        return pieces.mapIndexed { i, p ->
            val m = duration.find(p)
            val sec = m?.groupValues?.get(1)?.let { toWestern(it).toIntOrNull() } ?: defaultSeconds
            val clean = if (m != null) p.removeRange(m.range).trim().trim(',', '،', '-') else p
            Scene(i + 1, clean.replace('\n', ' ').trim(), sec.coerceIn(1, MAX_SCENE_SECONDS))
        }
    }

    /**
     * تحويل المشاهد إلى طابور مقاطع بالترتيب.
     * المشهد الأطول من مدة المقطع الواحد يُقسَّم إلى أجزاء، الجزء الأول بنص المشهد
     * والأجزاء التالية تمديد له بقالب التمديد.
     */
    fun plan(
        scenes: List<Scene>, clipSeconds: Int, style: String, extendTemplate: String, bible: String = ""
    ): List<Step> {
        val steps = mutableListOf<Step>()
        val clip = clipSeconds.coerceIn(2, MAX_SCENE_SECONDS)
        for (s in scenes) {
            val parts = ceil(s.seconds / clip.toDouble()).toInt().coerceAtLeast(1)
            var remaining = s.seconds
            for (p in 1..parts) {
                val sec = min(clip, remaining); remaining -= sec
                val base = if (p == 1) s.text
                else PromptStore.fill(extendTemplate, s.text, "the scene continues naturally (part $p of $parts)")
                val prompt = buildString {
                    if (bible.isNotBlank()) append("Characters and setting (keep exactly the same in every clip): ")
                        .append(bible.trim().trimEnd('.')).append(".\n")
                    if (s.number > 1 && p == 1) append("Next scene of the same story, same characters with identical faces, hair and outfits. ")
                    append(base)
                    if (style.isNotBlank()) append(". Style: ").append(style.trim())
                    append(". Duration: ${sec} seconds.")
                }
                steps.add(Step(s, p, parts, sec, prompt))
            }
        }
        return steps
    }

    private fun toWestern(s: String) = s.map { c -> if (c in '٠'..'٩') ('0' + (c - '٠')) else c }.joinToString("")
}
