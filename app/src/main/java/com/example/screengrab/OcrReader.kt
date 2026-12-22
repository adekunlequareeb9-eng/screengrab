package com.example.screengrab

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One line of text as seen on screen. */
class SeenLine(val r: Rect, val s: String)

/**
 * Reads the text that is actually drawn inside the box: screenshot, crop, recognise.
 * Used for reader apps that do not hand their text over line by line.
 * read() blocks, so call it from a background thread only.
 */
class OcrReader(private val service: AccessibilityService) {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var lastShot = 0L

    @TargetApi(30)
    fun read(region: Rect?, edge: Int): List<SeenLine> {
        // Android refuses screenshots that come too close together.
        val wait = lastShot + 400L - SystemClock.uptimeMillis()
        if (wait > 0) Thread.sleep(wait)
        val full = screenshot()
        val area = Rect(0, 0, full.width, full.height)
        if (region != null) {
            if (!area.intersect(region)) return emptyList()
            // Stay inside the outline drawn around the box.
            area.inset(edge, edge)
        }
        if (area.width() <= 0 || area.height() <= 0) return emptyList()
        val crop = Bitmap.createBitmap(full, area.left, area.top, area.width(), area.height())
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(crop, 0)), 5, TimeUnit.SECONDS)
        val out = ArrayList<SeenLine>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val b = line.boundingBox ?: continue
                // A line sliced by the edge reads wrongly; it is picked up after the next scroll.
                if (b.top <= 2 || b.bottom >= crop.height - 2) continue
                val r = Rect(b)
                r.offset(area.left, area.top)
                out.add(SeenLine(r, line.text.trim()))
            }
        }
        return out
    }

    @TargetApi(30)
    private fun screenshot(): Bitmap {
        val done = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var error = "timed out"
        lastShot = SystemClock.uptimeMillis()
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                    } finally {
                        buffer.close()
                        done.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    error = "error $errorCode"
                    done.countDown()
                }
            }
        )
        done.await(3, TimeUnit.SECONDS)
        return bitmap ?: throw IllegalStateException("screenshot $error")
    }
}
