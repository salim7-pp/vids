package com.vidsstudio.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.util.zip.ZipInputStream

/** قراءة نص البرومبت من ملف: txt / md / srt / docx */
object FileText {

    fun read(ctx: Context, uri: Uri): String {
        val name = displayName(ctx, uri).lowercase()
        val mime = ctx.contentResolver.getType(uri) ?: ""
        return when {
            name.endsWith(".docx") || mime.contains("wordprocessingml") -> readDocx(ctx, uri)
            name.endsWith(".pdf") || mime == "application/pdf" ->
                throw IllegalArgumentException("ملفات PDF غير مدعومة — احفظ البرومبت كملف txt أو Word (docx)")
            else -> ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                .toString(Charsets.UTF_8).removePrefix("﻿")
        }
    }

    private fun readDocx(ctx: Context, uri: Uri): String {
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "word/document.xml") {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        return xml
                            .replace(Regex("</w:p>"), "\n")
                            .replace(Regex("<w:br[^>]*/>"), "\n")
                            .replace(Regex("<w:tab[^>]*/>"), " ")
                            .replace(Regex("<[^>]+>"), "")
                            .replace("&lt;", "<").replace("&gt;", ">")
                            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                            .lines().joinToString("\n") { it.trim() }
                            .replace(Regex("\n{3,}"), "\n\n").trim()
                    }
                }
            }
        }
        throw IllegalArgumentException("ملف Word غير صالح")
    }

    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0) ?: ""
        }
        return uri.lastPathSegment ?: ""
    }
}
