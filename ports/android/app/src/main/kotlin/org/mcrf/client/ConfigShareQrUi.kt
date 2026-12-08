package org.mcrf.client

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal object ConfigShareQrUi {
    fun show(activity: MainActivity, link: String) {
        var prepared: ConfigShareQr.Frames? = null
        var first: Bitmap? = null
        ConfigShareUi.withProgress(activity, "Передача по QR", "Готовим QR-код…", MainActivity.Operation {
            prepared = ConfigShareQr.prepare(link)
            first = prepared?.let { createBitmap(it, 0) }
            ""
        }) {
            val frames = prepared
            val initial = first
            if (frames == null || initial == null) showFallback(activity, link)
            else showFrames(activity, frames, initial)
        }
    }

    private fun createBitmap(frames: ConfigShareQr.Frames, index: Int): Bitmap {
        val matrix = frames.matrix(index)
        val size = ConfigShareQr.SIZE
        val pixels = IntArray(size * size) { pixel ->
            if (matrix[pixel % size, pixel / size]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun showFrames(activity: MainActivity, frames: ConfigShareQr.Frames, initial: Bitmap) {
        val multiple = frames.count > 1
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(8))
        }
        body.addView(TextView(activity).apply {
            text = if (multiple) "Откройте сканер MCRF на другом устройстве. Показывайте коды по очереди, дожидаясь приёма каждой части."
                else "Отсканируйте код в MCRF на другом устройстве."
            textSize = 16f
            setTextColor(Loft.INK)
        })
        val progress = TextView(activity).apply {
            tag = "config-share-qr-progress"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Loft.INK)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = if (multiple) View.VISIBLE else View.GONE
        }
        body.addView(progress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(12) })
        val image = ImageView(activity).apply {
            adjustViewBounds = true
            maxHeight = minOf(activity.dp(420), (resources.displayMetrics.heightPixels * .5f).toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "QR-код конфигурации MCRF"
        }
        body.addView(image, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(12) })

        val back = StandardButtons.style(activity, Button(activity), "Назад")
        val next = StandardButtons.style(activity, Button(activity), "Далее", primary = true)
        if (multiple) {
            val navigation = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            navigation.addView(back, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = activity.dp(8) })
            navigation.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(navigation, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(12) })
        }
        val dialog = ThemedDialogBuilder(activity).setTitle("Передать конфигурацию по QR")
            .setView(CompactUi.scroll(activity, body, fraction = .66f)).setNegativeButton("Закрыть", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dialog.setOnDismissListener { image.setImageDrawable(null) }

        var index = 0
        fun navigation(loading: Boolean) {
            if (!multiple) return
            progress.text = if (loading) "Готовим QR-код…" else "Часть ${index + 1} из ${frames.count}"
            back.isEnabled = !loading && index > 0
            next.isEnabled = !loading && index < frames.count - 1
        }
        fun render(bitmap: Bitmap) {
            image.setImageDrawable(BitmapDrawable(activity.resources, bitmap).apply { setFilterBitmap(false) })
        }
        fun goTo(target: Int) {
            if (target !in 0 until frames.count || activity.working()) return
            navigation(true)
            var bitmap: Bitmap? = null
            activity.runAfterSuccess(MainActivity.Operation {
                bitmap = createBitmap(frames, target)
                ""
            }, false, Runnable {
                if (dialog.isShowing) bitmap?.let { index = target; render(it) }
            }, Runnable { if (dialog.isShowing) navigation(false) })
        }
        back.setOnClickListener { goTo(index - 1) }
        next.setOnClickListener { goTo(index + 1) }
        render(initial)
        navigation(false)
        dialog.show()
    }

    private fun showFallback(activity: MainActivity, link: String) {
        val dialog = ThemedDialogBuilder(activity).setTitle("Передать конфигурацию по QR")
            .setMessage("Конфигурация слишком велика для передачи по QR. Используйте локальную сеть или скопируйте ключ.")
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Копировать ключ") { _, _ -> ConfigShareUi.copyKey(activity, link) }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }
}
