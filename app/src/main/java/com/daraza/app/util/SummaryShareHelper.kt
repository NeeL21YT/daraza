package com.daraza.app.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.daraza.app.R
import java.io.File
import java.io.FileOutputStream

data class ShareCardRow(
    val label: String,
    val value: String,
    val emphasizeValue: Boolean = false,
)

data class ShareCardSpec(
    val brandTitle: String,
    val headerTitle: String,
    val headerSubtitle: String?,
    val highlightLabel: String,
    val highlightValue: String,
    val rows: List<ShareCardRow>,
    val footer: String,
    val subject: String,
    val plainTextBody: String,
)

object SummaryShareHelper {
    private const val CARD_WIDTH_PX = 1080
    private const val CACHE_DIR = "shared_summaries"

    fun shareAsText(
        context: Context,
        spec: ShareCardSpec,
        chooserTitle: String,
        noAppMessage: String,
        onError: (String) -> Unit,
    ) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, spec.subject)
            putExtra(Intent.EXTRA_TEXT, spec.plainTextBody)
        }
        launchChooser(context, intent, chooserTitle, noAppMessage, onError)
    }

    fun shareAsImage(
        context: Context,
        spec: ShareCardSpec,
        chooserTitle: String,
        noAppMessage: String,
        onError: (String) -> Unit,
    ) {
        val bitmap = renderCardBitmap(context, spec)
        val uri = try {
            writePngAndGetUri(context, bitmap)
        } finally {
            bitmap.recycle()
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_SUBJECT, spec.subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(spec.subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        launchChooser(context, intent, chooserTitle, noAppMessage, onError)
    }

    internal fun writePngAndGetUri(context: Context, bitmap: Bitmap): Uri {
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { old -> old.delete() }
        val file = File(dir, "daraza-summary-${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    internal fun renderCardBitmap(context: Context, spec: ShareCardSpec): Bitmap {
        val outerPad = 48f
        val cardPad = 48f
        val innerWidth = (CARD_WIDTH_PX - 2 * (outerPad + cardPad)).toInt()

        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D7EFE2")
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val heroTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 48f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val heroSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D7EFE2")
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val highlightLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B5533")
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val highlightValuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B5533")
            textSize = 58f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val rowLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4B5C53")
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val rowValuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#14211A")
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5D6E64")
            textSize = 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val headerTitleLayout = staticLayout(spec.headerTitle, heroTitlePaint, innerWidth - 130)
        val headerSubLayout = spec.headerSubtitle?.let { staticLayout(it, heroSubPaint, innerWidth - 130) }
        val heroHeight = 64f + 42f + headerTitleLayout.height + (headerSubLayout?.height?.plus(12f) ?: 0f) + 44f

        val highlightBoxHeight = 40f + 42f + 12f + 72f + 36f
        val labelColWidth = (innerWidth * 0.50f).toInt()
        val valueColWidth = innerWidth - labelColWidth - 24
        val rowLayouts = spec.rows.map { row ->
            val l = staticLayout(row.label, rowLabelPaint, labelColWidth)
            val vPaint = if (row.emphasizeValue) TextPaint(rowValuePaint).apply { color = Color.parseColor("#0B633A") } else rowValuePaint
            val v = staticLayout(row.value, vPaint, valueColWidth, Layout.Alignment.ALIGN_OPPOSITE)
            Triple(l, v, maxOf(l.height, v.height) + 40)
        }
        val rowsBlockHeight = rowLayouts.sumOf { it.third }.toFloat()
        val footerHeight = 76f

        val cardHeight = heroHeight + 36f + highlightBoxHeight + 28f + rowsBlockHeight + footerHeight + 36f
        val totalHeight = (outerPad * 2 + cardHeight).toInt()

        val bitmap = Bitmap.createBitmap(CARD_WIDTH_PX, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.parseColor("#F8F7F2"))

        val cardRect = RectF(outerPad, outerPad, CARD_WIDTH_PX - outerPad, totalHeight - outerPad)
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E4DD")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(cardRect, 40f, 40f, cardFill)
        canvas.drawRoundRect(cardRect, 40f, 40f, cardBorder)

        // Top emerald gradient banner (clipped nicely inside card corners via top radius)
        val heroRect = RectF(cardRect.left, cardRect.top, cardRect.right, cardRect.top + heroHeight)
        val heroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                heroRect.left,
                heroRect.top,
                heroRect.right,
                heroRect.bottom,
                Color.parseColor("#0A5C35"),
                Color.parseColor("#167E4D"),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.save()
        val cardClip = android.graphics.Path().apply { addRoundRect(cardRect, 40f, 40f, android.graphics.Path.Direction.CW) }
        canvas.clipPath(cardClip)
        canvas.drawRect(heroRect, heroPaint)
        canvas.restore()

        val contentLeft = cardRect.left + cardPad
        var y = cardRect.top + 44f
        canvas.drawText(spec.brandTitle, contentLeft, y + 30f, brandPaint)

        // Draw Daraza cabinet emblem on top-right of banner
        ContextCompat.getDrawable(context, R.drawable.daraza_dashboard_logo)?.let { logo ->
            val logoSize = 96
            val lx = (cardRect.right - cardPad - logoSize).toInt()
            val ly = (cardRect.top + 44f).toInt()
            logo.setBounds(lx, ly, lx + logoSize, ly + logoSize)
            logo.draw(canvas)
        }

        y += 52f
        canvas.save()
        canvas.translate(contentLeft, y)
        headerTitleLayout.draw(canvas)
        y += headerTitleLayout.height
        if (headerSubLayout != null) {
            y += 12f
            canvas.translate(0f, headerTitleLayout.height + 12f)
            headerSubLayout.draw(canvas)
            y += headerSubLayout.height
        }
        canvas.restore()

        y = heroRect.bottom + 36f
        val highlightRect = RectF(contentLeft, y, cardRect.right - cardPad, y + highlightBoxHeight)
        val mintFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E7F3EA") }
        canvas.drawRoundRect(highlightRect, 28f, 28f, mintFill)
        canvas.drawText(spec.highlightLabel, highlightRect.left + 32f, highlightRect.top + 56f, highlightLabelPaint)
        val maxHighlightWidth = highlightRect.width() - 64f
        while (highlightValuePaint.measureText(spec.highlightValue) > maxHighlightWidth && highlightValuePaint.textSize > 28f) {
            highlightValuePaint.textSize -= 2f
        }
        canvas.drawText(spec.highlightValue, highlightRect.left + 32f, highlightRect.top + 132f, highlightValuePaint)

        y = highlightRect.bottom + 28f
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E4DD")
            strokeWidth = 2f
        }
        rowLayouts.forEachIndexed { index, (labelL, valueL, rowH) ->
            if (index > 0) {
                canvas.drawLine(contentLeft, y, cardRect.right - cardPad, y, dividerPaint)
            }
            canvas.save()
            canvas.translate(contentLeft, y + 20f)
            labelL.draw(canvas)
            canvas.restore()
            canvas.save()
            canvas.translate(contentLeft + labelColWidth + 24f, y + 20f)
            valueL.draw(canvas)
            canvas.restore()
            y += rowH
        }

        canvas.drawLine(contentLeft, y + 8f, cardRect.right - cardPad, y + 8f, dividerPaint)
        canvas.drawText(spec.footer, contentLeft, y + 58f, footerPaint)

        return bitmap
    }

    private fun staticLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, width.coerceAtLeast(100))
        .setAlignment(alignment)
        .setIncludePad(false)
        .build()

    private fun launchChooser(
        context: Context,
        sendIntent: Intent,
        chooserTitle: String,
        noAppMessage: String,
        onError: (String) -> Unit,
    ) {
        try {
            val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            onError(noAppMessage)
        }
    }
}
