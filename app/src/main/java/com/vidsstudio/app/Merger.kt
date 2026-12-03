package com.vidsstudio.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File

data class Clip(val uri: Uri, val name: String)

/** دمج عدة مقاطع في فيديو واحد على الجهاز باستخدام Media3 Transformer */
@OptIn(UnstableApi::class)
object Merger {

    interface Listener {
        fun onProgress(percent: Int)
        fun onDone(savedName: String, uri: Uri?)
        fun onError(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var running: Transformer? = null

    val isRunning get() = running != null

    /** مقاطع المشاهد المحفوظة (scene_XX_part_Y.mp4) مرتبة حسب المشهد ثم الجزء */
    fun findSceneClips(ctx: Context): List<Clip> {
        val result = mutableListOf<Clip>()
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val proj = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME)
        val sel = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("${Environment.DIRECTORY_MOVIES}/VidsStudio%", "scene%")
        ctx.contentResolver.query(collection, proj, sel, args, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                val name = c.getString(nameCol)
                if (!sceneRegex.matches(name)) continue
                result.add(Clip(ContentUris.withAppendedId(collection, c.getLong(idCol)), name))
            }
        }
        // إذا نُزّل نفس المقطع مرتين يحمل النظام اسماً مثل "scene_01_part_1 (1).mp4": نأخذ الأحدث فقط
        return result
            .groupBy { key(it.name) }
            .map { (_, list) -> list.maxByOrNull { ContentUris.parseId(it.uri) }!! }
            .sortedWith(compareBy({ key(it.name).first }, { key(it.name).second }))
    }

    private val sceneRegex = Regex("""scene_(\d+)_part_(\d+).*\.mp4""", RegexOption.IGNORE_CASE)
    private fun key(name: String): Pair<Int, Int> {
        val m = sceneRegex.find(name) ?: return 0 to 0
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    /**
     * يدمج المقاطع بالترتيب المعطى.
     * maxSecondsPerClip: قصّ كل مقطع عند هذا الحد (0 = بدون قصّ).
     */
    fun merge(
        ctx: Context,
        clips: List<Clip>,
        outName: String,
        height: Int = 720,
        maxSecondsPerClip: Int = 0,
        listener: Listener
    ) {
        if (clips.isEmpty()) { listener.onError("لا توجد مقاطع للدمج"); return }
        if (running != null) { listener.onError("هناك عملية دمج جارية"); return }

        val app = ctx.applicationContext
        val out = File(app.cacheDir, "merge_${System.currentTimeMillis()}.mp4")

        val items = clips.map { clip ->
            val mi = MediaItem.Builder().setUri(clip.uri).apply {
                if (maxSecondsPerClip > 0) setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setEndPositionMs(maxSecondsPerClip * 1000L).build()
                )
            }.build()
            // توحيد الارتفاع حتى تتوافق مقاطع بأبعاد مختلفة
            EditedMediaItem.Builder(mi)
                .setEffects(Effects(listOf(), listOf(Presentation.createForHeight(height))))
                .build()
        }

        val composition = Composition.Builder(EditedMediaItemSequence(items))
            .experimentalSetForceAudioTrack(true) // مقاطع بلا صوت لا تكسر الدمج
            .build()

        val transformer = Transformer.Builder(app)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    running = null
                    Thread {
                        try {
                            val uri = out.inputStream().use { MediaSaver.saveVideo(app, outName, "video/mp4", it) }
                            out.delete()
                            main.post { listener.onDone(outName, uri) }
                        } catch (e: Exception) {
                            main.post { listener.onError("فشل الحفظ: ${e.message}") }
                        }
                    }.start()
                }

                override fun onError(
                    composition: Composition, exportResult: ExportResult, exportException: ExportException
                ) {
                    running = null
                    out.delete()
                    listener.onError(exportException.message ?: "خطأ في الدمج")
                }
            })
            .build()

        running = transformer
        transformer.start(composition, out.absolutePath)

        val holder = ProgressHolder()
        main.post(object : Runnable {
            override fun run() {
                val t = running ?: return
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) listener.onProgress(holder.progress)
                main.postDelayed(this, 400)
            }
        })
    }

    fun cancel() {
        running?.cancel()
        running = null
    }
}
