package com.vidsstudio.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** دمج يدوي: اختر أي فيديوهات، رتّبها، ثم ادمجها في ملف واحد */
class MergeActivity : AppCompatActivity() {

    private val clips = mutableListOf<Clip>()
    private lateinit var list: ListView
    private lateinit var adapter: BaseAdapter
    private lateinit var info: TextView
    private lateinit var trim30: CheckBox
    private lateinit var quality: Spinner

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            clips.add(Clip(uri, displayName(uri)))
        }
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
        }
        root.addView(TextView(this).apply {
            text = "دمج المقاطع"; textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        info = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2); setTextColor(0xFF444746.toInt()) }
        root.addView(info)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(MaterialButton(this).apply {
            text = "إضافة فيديوهات"
            setOnClickListener { pick.launch(arrayOf("video/*")) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "مقاطع المشاهد"
            setOnClickListener {
                val found = Merger.findSceneClips(this@MergeActivity)
                if (found.isEmpty()) toast("لا توجد مقاطع مشاهد محفوظة")
                else { clips.clear(); clips.addAll(found); refresh() }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = pad / 2 })
        root.addView(row)
        root.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "ترتيب حسب وقت التنزيل (لمقاطع Chrome)"
            setOnClickListener {
                val sorted = clips.sortedBy { modifiedTime(it.uri) }
                clips.clear(); clips.addAll(sorted); refresh()
                toast("رُتّبت من الأقدم إلى الأحدث")
            }
        })

        val opts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        trim30 = CheckBox(this).apply { text = "حدّ 30ث لكل مقطع"; isChecked = true }
        opts.addView(trim30, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quality = Spinner(this).apply {
            adapter = ArrayAdapter(this@MergeActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("720p", "1080p", "480p"))
        }
        opts.addView(quality)
        root.addView(opts)

        list = ListView(this)
        adapter = object : BaseAdapter() {
            override fun getCount() = clips.size
            override fun getItem(p: Int) = clips[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
                val r = LinearLayout(this@MergeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, pad / 3, 0, pad / 3)
                }
                r.addView(TextView(this@MergeActivity).apply {
                    text = "${p + 1}. ${clips[p].name}"; textSize = 14f
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                fun btn(label: String, action: () -> Unit) = Button(this@MergeActivity, null, android.R.attr.borderlessButtonStyle).apply {
                    text = label; minWidth = 0; minimumWidth = 0; setPadding(pad / 2, 0, pad / 2, 0)
                    setOnClickListener { action(); refresh() }
                }
                r.addView(btn("▲") { if (p > 0) clips.add(p - 1, clips.removeAt(p)) })
                r.addView(btn("▼") { if (p < clips.lastIndex) clips.add(p + 1, clips.removeAt(p)) })
                r.addView(btn("✕") { clips.removeAt(p) })
                return r
            }
        }
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(MaterialButton(this).apply {
            text = "دمج وتحميل"
            setBackgroundColor(0xFF188038.toInt())
            setOnClickListener { merge() }
        })

        setContentView(root)
        // عند الفتح: تحميل مقاطع المشاهد تلقائياً إن وُجدت
        clips.addAll(Merger.findSceneClips(this))
        refresh()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        info.text = if (clips.isEmpty()) "أضف فيديوهات أو حمّل مقاطع المشاهد المحفوظة. رتّبها بالأسهم ثم ادمجها."
        else "${clips.size} مقطع — سيُدمج بالترتيب الظاهر"
    }

    private fun merge() {
        if (clips.size < 2) { toast("اختر مقطعين على الأقل"); return }
        val height = when (quality.selectedItemPosition) { 1 -> 1080; 2 -> 480; else -> 720 }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; setPadding(48, 32, 48, 0) }
        val d = AlertDialog.Builder(this).setTitle("جارٍ الدمج…").setView(bar).setCancelable(false)
            .setNegativeButton("إلغاء") { _, _ -> Merger.cancel() }.show()
        val name = "merged_${System.currentTimeMillis() / 1000}.mp4"
        Merger.merge(this, clips.toList(), name, height,
            if (trim30.isChecked) ScenePlanner.MAX_SCENE_SECONDS else 0,
            object : Merger.Listener {
                override fun onProgress(percent: Int) { bar.progress = percent; d.setTitle("جارٍ الدمج… $percent%") }
                override fun onDone(savedName: String, uri: Uri?) {
                    d.dismiss()
                    AlertDialog.Builder(this@MergeActivity).setTitle("تم الدمج 🎬")
                        .setMessage("حُفظ في: Movies/VidsStudio/$savedName")
                        .setPositiveButton("تشغيل") { _, _ ->
                            if (uri != null) startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }
                        .setNeutralButton("مشاركة") { _, _ ->
                            if (uri != null) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                                .setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "مشاركة"))
                        }
                        .setNegativeButton("إغلاق", null).show()
                }
                override fun onError(message: String) { d.dismiss(); toast("فشل الدمج: $message") }
            })
    }

    private fun modifiedTime(uri: Uri): Long = try {
        contentResolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L } ?: 0L
    } catch (e: Exception) {
        try {
            contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)
                ?.use { if (it.moveToFirst()) it.getLong(0) * 1000 else 0L } ?: 0L
        } catch (_: Exception) { 0L }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment ?: "video"
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
