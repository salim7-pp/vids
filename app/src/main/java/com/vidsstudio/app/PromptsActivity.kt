package com.vidsstudio.app

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** إدارة قوالب الأوامر. القالب الأول يُستخدم لتمديد المشاهد الطويلة تلقائياً. */
class PromptsActivity : AppCompatActivity() {

    private lateinit var items: MutableList<PromptTemplate>
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        items = PromptStore.all(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
        }
        root.addView(TextView(this).apply {
            text = "قوالب الأوامر"; textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "استخدم {مشهد} و {حركة} داخل القالب. القالب الأول ⭐ يُستعمل لتمديد المشاهد الأطول من مقطع واحد. اضغط مطولاً لجعله الأول."
            setTextColor(0xFF444746.toInt()); setPadding(0, pad / 2, 0, pad / 2)
        })

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(this).apply { this.adapter = this@PromptsActivity.adapter }
        list.setOnItemClickListener { _, _, pos, _ -> edit(pos) }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            items.add(0, items.removeAt(pos)); persist(); true
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(MaterialButton(this).apply { text = "قالب جديد"; setOnClickListener { edit(-1) } })
        setContentView(root)
        render()
    }

    private fun render() {
        adapter.clear()
        adapter.addAll(items.mapIndexed { i, t -> (if (i == 0) "⭐ " else "") + t.title })
    }

    private fun persist() { PromptStore.save(this, items); render() }

    private fun edit(pos: Int) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val title = EditText(this).apply { hint = "العنوان"; setText(items.getOrNull(pos)?.title ?: "") }
        val body = EditText(this).apply {
            hint = "نص القالب"; minLines = 4; setText(items.getOrNull(pos)?.body ?: "")
            textDirection = View.TEXT_DIRECTION_ANY_RTL
        }
        box.addView(title); box.addView(body)
        AlertDialog.Builder(this)
            .setTitle(if (pos < 0) "قالب جديد" else "تعديل القالب")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val t = PromptTemplate(title.text.toString().ifBlank { "قالب" }, body.text.toString())
                if (pos < 0) items.add(t) else items[pos] = t
                persist()
            }
            .apply { if (pos >= 0) setNeutralButton("حذف") { _, _ -> items.removeAt(pos); persist() } }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
