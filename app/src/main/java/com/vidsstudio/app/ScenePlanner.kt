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
        """^\s*(?:\*\*)?\s*(?:(?:ال|لل|ل)?مشهد|scène|scene|shot|لقطة)\s*(?:رقم\s*)?([0-9٠-٩]+|الأول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع|العاشر|الحادي عشر|الثاني عشر|الثالث عشر|الرابع عشر|الخامس عشر)?\s*(?:\*\*)?\s*[:：\-–—.)]?\s*(.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val numbered = Regex("""^\s*(?:#\s*)?([0-9٠-٩]{1,2})\s*[.)\-–:]\s+(.*)$""")
    private val timeRange = Regex("""\(?\s*(\d{1,2}):(\d{2})\s*[-–—~]\s*(\d{1,2}):(\d{2})\s*\)?""")
    private val duration = Regex(
        """\(?\s*([0-9٠-٩]{1,3})\s*(?:ثانية|ثواني|ثوان|ث|seconds?|secs?|s)(?![A-Za-z\u0600-\u06FF])\s*\)?""",
        RegexOption.IGNORE_CASE
    )

    /** تحليل نص فيه عدة مشاهد. إن لم توجد عناوين، تُعتبر كل فقرة مشهداً. */
    /** إزالة الرموز قبل العنوان: ### ، ** ، 🎬 ، • ، - ، > */
    private val lead = Regex("""^[\s#*>•·▪►▶✦★\-–—_~`\p{So}\p{Sk}\uFE0F\u200D\u200F\u200E]+""")
    private fun norm(line: String): String =
        line.trim().replace(lead, "").replace("**", "").replace("__", "").trim()

    private fun isHeader(line: String): Boolean {
        val l = norm(line)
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
            val line = norm(raw)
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
            // مدة من مجال زمني مثل (0:00–0:16) أو من «20 ثانية»
            val r = timeRange.find(toWestern(p))
            val m = if (r == null) duration.find(p) else null
            val sec = when {
                r != null -> {
                    val g = r.groupValues
                    (g[3].toInt() * 60 + g[4].toInt()) - (g[1].toInt() * 60 + g[2].toInt())
                }
                m != null -> toWestern(m.groupValues[1]).toIntOrNull() ?: defaultSeconds
                else -> defaultSeconds
            }.let { if (it <= 0) defaultSeconds else it }
            val clean = when {
                r != null -> toWestern(p).removeRange(r.range).replace("()", "").trim().trim(',', '،', '-', '—', '–', ':').trim()
                m != null -> p.removeRange(m.range).trim().trim(',', '،', '-')
                else -> p
            }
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
                    // رقم المشهد ونصه أولاً حتى يظهر الفرق بين مشهد وآخر
                    append("المشهد ${s.number}")
                    if (parts > 1) append(" — الجزء $p من $parts")
                    append(": ")
                    append(base.trim().trimEnd('.')).append(".")
                    if (style.isNotBlank()) append(" Style: ").append(style.trim()).append(".")
                    append(" Duration: ${sec} seconds.")
                    if (bible.isNotBlank()) {
                        append("\n\nالشخصيات والمكان (نفسها تماماً في كل المشاهد، نفس الوجوه والشعر والملابس): ")
                        append(bible.trim())
                    }
                    if (s.number > 1 || p > 1) append("\nتابع القصة من المشهد السابق بنفس الشخصيات.")
                }
                steps.add(Step(s, p, parts, sec, prompt))
            }
        }
        return steps
    }

    /**
     * برومبت كامل جاهز للّصق في Google Vids دفعة واحدة:
     * وصف الشخصيات أولاً، ثم كل مشهد بمدته (30 ثانية كحد أقصى) ووقته في الفيديو،
     * مع تكرار ذكر الشخصيات في كل مشهد حتى لا يغيّرها Vids.
     */
    fun forVids(fullText: String, defaultSeconds: Int, style: String): String {
        val bible = characterBible(fullText)
        val scenes = parse(fullText, defaultSeconds)
        var t = 0
        fun mmss(x: Int) = "%d:%02d".format(x / 60, x % 60)
        return buildString {
            if (bible.isNotBlank()) {
                append("الشخصيات والمكان (ثابتة في كل المشاهد، بنفس الوجوه والملابس): ").append(bible).append("\n")
            }
            if (style.isNotBlank()) append("الأسلوب: ").append(style.trim()).append("\n")
            append("قسّم الفيديو إلى ${scenes.size} مشاهد بالترتيب التالي، ولا يتجاوز أي مشهد ${MAX_SCENE_SECONDS} ثانية:\n\n")
            for (sc in scenes) {
                append("المشهد ${sc.number} (${mmss(t)}–${mmss(t + sc.seconds)}، ${sc.seconds} ثانية): ")
                append(sc.text.trim().trimEnd('.'))
                if (bible.isNotBlank() && sc.number > 1) append(". نفس الشخصيات تماماً كما في المشهد السابق")
                append(".\n\n")
                t += sc.seconds
            }
        }.trim()
    }

    private fun toWestern(s: String) = s.map { c -> if (c in '٠'..'٩') ('0' + (c - '٠')) else c }.joinToString("")
}
