package com.egp.coins

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

private const val MATCH = -1
private const val WRAP = -2

class MainActivity : ComponentActivity() {

    private enum class S { HOME, CAMERA, PHOTO, RESULT }

    private class Summary(val text: String, val speech: String)

    private var state = S.HOME
    private val bg = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val detector by lazy { Detector(applicationContext) }
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var bitmap: Bitmap? = null
    private var speech = ""
    private var busy = false
    private var lastLive = 0L
    private val objDetector by lazy { ObjectDetector(applicationContext) }

    private lateinit var root: LinearLayout
    private lateinit var stage: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var imageView: ImageView
    private lateinit var hint: TextView
    private lateinit var overlay: BoxOverlay
    private lateinit var liveText: TextView
    private lateinit var resultScroll: ScrollView
    private lateinit var resultText: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var gestures: GestureDetector

    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadFromGallery(uri)
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) openCamera() else say("لم يتم السماح باستخدام الكاميرا")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        setContentView(root)

        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!onButtons(e) && !busy) doubleTapAction()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!onButtons(e) && !busy) longPressAction()
            }
        })

        tts = TextToSpeech(this) { status -> onTtsInit(status) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (state == S.HOME) finish() else goHome()
            }
        })
        render()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        provider?.unbindAll()
        bg.shutdown()
        super.onDestroy()
    }

    // ---------- صوت ----------

    private fun onTtsInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val t = tts ?: return
        var r = t.setLanguage(Locale.forLanguageTag("ar-EG"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            r = t.setLanguage(Locale.forLanguageTag("ar"))
        }
        ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        t.setSpeechRate(0.95f)
        if (ttsReady) {
            say("أهلا بك في عداد العملات. اضغط مرتين لفتح الكاميرا. أو اضغط مطولا لاختيار صورة من المعرض.")
        } else {
            toast("ثبّت صوت اللغة العربية من إعدادات تحويل النص إلى كلام")
        }
    }

    private fun say(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "egp")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- الإيماءات ----------

    private fun onButtons(e: MotionEvent): Boolean {
        val r = Rect()
        buttons.getGlobalVisibleRect(r)
        return r.contains(e.rawX.toInt(), e.rawY.toInt())
    }

    private fun doubleTapAction() {
        when (state) {
            S.HOME -> openCamera()
            S.CAMERA -> capture(false)
            S.PHOTO -> runCount(true)
            S.RESULT -> say(speech)
        }
    }

    private fun longPressAction() {
        when (state) {
            S.HOME -> gallery.launch("image/*")
            S.CAMERA -> goHome()
            S.PHOTO, S.RESULT -> openCamera()
        }
    }

    // ---------- الواجهة ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(2), Color.WHITE)
    }

    private fun btnBg(primary: Boolean): StateListDrawable {
        val normal = rounded(if (primary) Color.WHITE else Color.BLACK, 28)
        val pressed = rounded(if (primary) Color.LTGRAY else Color.DKGRAY, 28)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val title = TextView(this).apply {
            text = "عداد العملات المصرية"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(16))
        }
        root.addView(title, LinearLayout.LayoutParams(MATCH, WRAP))

        stage = FrameLayout(this).apply {
            background = rounded(Color.BLACK, 24)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
        imageView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        hint = TextView(this).apply {
            text = "اضغط مرتين على الشاشة لفتح الكاميرا\n\nاضغط مطولا لاختيار صورة من المعرض"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        overlay = BoxOverlay(this)
        liveText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(Color.argb(210, 0, 0, 0), 20)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        stage.addView(previewView, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(imageView, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(hint, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(liveText, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            setMargins(dp(10), dp(10), dp(10), dp(10))
        })
        root.addView(stage, LinearLayout.LayoutParams(MATCH, 0, 1f))

        resultScroll = ScrollView(this).apply {
            background = rounded(Color.BLACK, 24)
            visibility = View.GONE
        }
        resultText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        resultScroll.addView(resultText)
        root.addView(resultScroll, LinearLayout.LayoutParams(MATCH, dp(190)).apply { topMargin = dp(12) })

        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(buttons, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    private fun addBtn(label: String, primary: Boolean, onClick: () -> Unit) {
        val b = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = btnBg(primary)
            stateListAnimator = null
            minHeight = dp(64)
            minimumHeight = dp(64)
            contentDescription = label
            setOnClickListener { if (!busy) onClick() }
        }
        val lp = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        }
        buttons.addView(b, lp)
    }

    private fun render() {
        previewView.visibility = if (state == S.CAMERA) View.VISIBLE else View.GONE
        imageView.visibility = if (state == S.PHOTO || state == S.RESULT) View.VISIBLE else View.GONE
        hint.visibility = if (state == S.HOME) View.VISIBLE else View.GONE
        overlay.visibility = if (state == S.CAMERA) View.VISIBLE else View.GONE
        liveText.visibility = if (state == S.CAMERA) View.VISIBLE else View.GONE
        resultScroll.visibility = if (state == S.RESULT) View.VISIBLE else View.GONE
        buttons.removeAllViews()
        when (state) {
            S.HOME -> {
                addBtn("الكاميرا", true) { openCamera() }
                addBtn("المعرض", false) { gallery.launch("image/*") }
            }
            S.CAMERA -> {
                addBtn("التقاط الصورة", true) { capture(true) }
                addBtn("رجوع", false) { goHome() }
            }
            S.PHOTO -> {
                addBtn("ابدأ العد", true) { runCount(true) }
                addBtn("صورة أخرى", false) { goHome() }
            }
            S.RESULT -> {
                addBtn("اقرأ النتيجة", true) { say(speech) }
                addBtn("صورة جديدة", false) { goHome() }
            }
        }
    }

    private fun goHome() {
        provider?.unbindAll()
        tts?.stop()
        state = S.HOME
        render()
        say("الشاشة الرئيسية. اضغط مرتين لفتح الكاميرا.")
    }

    // ---------- الكاميرا ----------

    private fun openCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        state = S.CAMERA
        lastLive = 0L
        overlay.clear()
        liveText.text = "جاري التحليل..."
        render()
        startCamera()
        say("الكاميرا مفتوحة وتحلل كل ثانيتين. اضغط مرتين لتصوير وعد العملات بالصوت.")
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .build()
                imageCapture = capture
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(bg) { image -> analyze(image) }
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
            } catch (e: Exception) {
                toast("تعذر تشغيل الكاميرا: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun capture(speakNow: Boolean) {
        val ic = imageCapture ?: return
        if (busy) return
        busy = true
        say("جاري التصوير")
        ic.takePicture(bg, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val bmp = limit(rotate(image.toBitmap(), image.imageInfo.rotationDegrees))
                    runOnUiThread {
                        busy = false
                        provider?.unbindAll()
                        showPhoto(bmp)
                        runCount(speakNow)
                    }
                } catch (e: Throwable) {
                    runOnUiThread { busy = false; toast("خطأ في التصوير: ${e.message}") }
                } finally {
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread { busy = false; say("تعذر التقاط الصورة"); toast(exception.message ?: "خطأ") }
            }
        })
    }

    // ---------- التحليل المباشر (كل ثانيتين، عرض فقط بدون نطق) ----------

    private fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (state != S.CAMERA || busy || now - lastLive < 2000) {
            image.close()
            return
        }
        lastLive = now
        try {
            val bmp = limit(rotate(image.toBitmap(), image.imageInfo.rotationDegrees), 1024)
            val coins = detector.detect(bmp)
            val objs = objDetector.detect(bmp).filter { o -> coins.none { c -> boxIou(o.box, c.box) > 0.3f } }
            runOnUiThread { if (state == S.CAMERA && !busy) showLive(bmp.width, bmp.height, coins, objs) }
        } catch (e: Throwable) {
            runOnUiThread { if (state == S.CAMERA) liveText.text = "خطأ في التحليل: ${e.message}" }
        } finally {
            image.close()
        }
    }

    private fun showLive(fw: Int, fh: Int, coins: List<Det>, objs: List<Obj>) {
        val items = ArrayList<Pair<String, RectF>>()
        for (c in coins) items.add(Pair(Denoms.names[c.cls], c.box))
        for (o in objs) items.add(Pair(o.label, o.box))
        overlay.set(fw, fh, items)

        val lines = ArrayList<String>()
        if (coins.isNotEmpty()) {
            var total = 0.0
            for (c in coins) total += Denoms.values[c.cls]
            val g = coins.groupBy { it.cls }.toList().sortedByDescending { Denoms.values[it.first] }
                .joinToString("، ") { "${it.second.size} × ${Denoms.names[it.first]}" }
            lines.add("عملات: ${coins.size}  |  المجموع: ${fmt(total)} جنيه")
            lines.add(g)
        }
        if (objs.isNotEmpty()) {
            val g = objs.groupBy { it.label }.toList()
                .joinToString("، ") { if (it.second.size > 1) "${it.first} × ${it.second.size}" else it.first }
            lines.add("أشياء: $g")
        }
        liveText.text = if (lines.isEmpty()) "لا أرى شيئا واضحا" else lines.joinToString("\n")
    }

    // ---------- الصور ----------

    private fun rotate(b: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return b
        val m = Matrix()
        m.postRotate(deg.toFloat())
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun limit(b: Bitmap, maxSide: Int = 2048): Bitmap {
        val m = max(b.width, b.height)
        if (m <= maxSide) return b
        val s = maxSide.toFloat() / m
        return Bitmap.createScaledBitmap(b, Math.round(b.width * s), Math.round(b.height * s), true)
    }

    private fun loadFromGallery(uri: Uri) {
        busy = true
        bg.execute {
            try {
                val src = ImageDecoder.createSource(contentResolver, uri)
                val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val m = max(info.size.width, info.size.height)
                    if (m > 2048) decoder.setTargetSampleSize(Math.ceil(m / 2048.0).toInt())
                }
                runOnUiThread {
                    busy = false
                    showPhoto(bmp)
                    say("تم اختيار الصورة. اضغط ابدأ العد. أو اضغط مرتين على الشاشة.")
                }
            } catch (e: Throwable) {
                runOnUiThread { busy = false; say("تعذر فتح الصورة"); toast("خطأ: ${e.message}") }
            }
        }
    }

    private fun showPhoto(bmp: Bitmap) {
        bitmap = bmp
        imageView.setImageBitmap(bmp)
        state = S.PHOTO
        render()
    }

    // ---------- العد ----------

    private fun runCount(speakNow: Boolean) {
        val bmp = bitmap ?: return
        if (busy) return
        busy = true
        bg.execute {
            try {
                val dets = detector.detect(bmp)
                val annotated = annotate(bmp, dets)
                val sum = summarize(dets)
                runOnUiThread {
                    busy = false
                    imageView.setImageBitmap(annotated)
                    resultText.text = sum.text
                    speech = sum.speech
                    state = S.RESULT
                    render()
                    if (speakNow) {
                        say(sum.speech)
                    } else {
                        say("تم التقاط الصورة وعد العملات. اضغط مرتين لسماع النتيجة. أو اضغط مطولا لتصوير جديد.")
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { busy = false; say("حدث خطأ أثناء التحليل"); toast("خطأ: ${e.message}") }
            }
        }
    }

    private val fmtr = DecimalFormat("0.##", DecimalFormatSymbols(Locale.US))
    private fun fmt(v: Double): String = fmtr.format(v)

    private fun summarize(d: List<Det>): Summary {
        if (d.isEmpty()) {
            return Summary(
                "لم يتم العثور على عملات.\nجرّب التصوير من مسافة أقرب وبإضاءة جيدة.",
                "لم أجد أي عملات في الصورة. جرّب التصوير من مسافة أقرب وبإضاءة جيدة."
            )
        }
        val groups = d.groupBy { it.cls }.toList().sortedByDescending { Denoms.values[it.first] }
        var total = 0.0
        for (x in d) total += Denoms.values[x.cls]

        val sb = StringBuilder()
        sb.append("المجموع: ").append(fmt(total)).append(" جنيه\n")
        sb.append("عدد العملات: ").append(d.size).append("   |   عدد الفئات: ").append(groups.size).append("\n\n")
        for ((c, list) in groups) {
            sb.append("• ").append(list.size).append(" × ").append(Denoms.names[c])
                .append(" = ").append(fmt(list.size * Denoms.values[c])).append("\n")
        }
        val speech = "تم العثور على ${d.size} عملة من ${groups.size} فئة. المجموع ${fmt(total)} جنيه. " +
            groups.joinToString(". ") { "${it.second.size} من فئة ${Denoms.names[it.first]}" }
        return Summary(sb.toString().trim(), speech)
    }

    private fun annotate(src: Bitmap, dets: List<Det>): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val stroke = max(3f, max(out.width, out.height) / 250f)
        val box = Paint().apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = stroke }
        val bgp = Paint().apply { style = Paint.Style.FILL; color = Color.BLACK }
        val txt = Paint().apply {
            color = Color.WHITE
            textSize = stroke * 7f
            isAntiAlias = true
            typeface = Typeface.DEFAULT_BOLD
        }
        for (d in dets) {
            c.drawRect(d.box, box)
            val label = Denoms.names[d.cls]
            val tw = txt.measureText(label) + stroke * 4
            val th = txt.textSize + stroke * 2
            val top = if (d.box.top - th >= 0) d.box.top - th else d.box.top
            c.drawRect(d.box.left, top, d.box.left + tw, top + th, bgp)
            c.drawText(label, d.box.left + stroke * 2, top + th - stroke * 1.5f, txt)
        }
        return out
    }
}


private class BoxOverlay(ctx: Context) : View(ctx) {
    private var fw = 0
    private var fh = 0
    private var items: List<Pair<String, RectF>> = emptyList()
    private val boxP = Paint().apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 5f; isAntiAlias = true }
    private val bgP = Paint().apply { style = Paint.Style.FILL; color = Color.BLACK }
    private val txtP = Paint().apply { color = Color.WHITE; textSize = 34f; isAntiAlias = true; typeface = Typeface.DEFAULT_BOLD }

    fun set(w: Int, h: Int, list: List<Pair<String, RectF>>) {
        fw = w; fh = h; items = list
        invalidate()
    }

    fun clear() {
        items = emptyList()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (fw == 0 || fh == 0) return
        val s = min(width.toFloat() / fw, height.toFloat() / fh)
        val ox = (width - fw * s) / 2f
        val oy = (height - fh * s) / 2f
        for ((label, r) in items) {
            val l = ox + r.left * s
            val t = oy + r.top * s
            val rr = ox + r.right * s
            val b = oy + r.bottom * s
            c.drawRect(l, t, rr, b, boxP)
            val tw = txtP.measureText(label) + 16f
            val th = txtP.textSize + 12f
            val ty = if (t - th >= 0f) t - th else t
            c.drawRect(l, ty, l + tw, ty + th, bgP)
            c.drawText(label, l + 8f, ty + th - 10f, txtP)
        }
    }
}
