package com.egp.coins

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class Det(val cls: Int, val conf: Float, val box: RectF)

object Denoms {
    // نفس ترتيب فئات النموذج (YOLO11n) من 0 إلى 13
    val values = doubleArrayOf(0.25, 0.25, 0.5, 0.5, 1.0, 1.0, 10.0, 10.0, 100.0, 20.0, 20.0, 200.0, 5.0, 50.0)
    val names = arrayOf(
        "ربع جنيه ورق", "ربع جنيه معدن", "نصف جنيه ورق", "نصف جنيه معدن",
        "جنيه ورق", "جنيه معدن", "10 جنيه", "10 جنيه جديد", "100 جنيه",
        "20 جنيه جديد", "20 جنيه", "200 جنيه", "5 جنيه", "50 جنيه"
    )
}

class Detector(context: Context) {

    private val interpreter: Interpreter

    init {
        val bytes = context.assets.open("currency.tflite").use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes)
        buf.rewind()
        val options = Interpreter.Options()
        options.setNumThreads(4)
        interpreter = Interpreter(buf, options)
    }

    fun detect(src: Bitmap): List<Det> {
        val w = src.width
        val h = src.height
        val scale = SIZE.toFloat() / max(w, h)
        val nw = Math.round(w * scale)
        val nh = Math.round(h * scale)
        val padX = (SIZE - nw) / 2
        val padY = (SIZE - nh) / 2

        val lb = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(lb)
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(src, null, Rect(padX, padY, padX + nw, padY + nh), Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(SIZE * SIZE)
        lb.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        lb.recycle()

        val input = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            input.putFloat(((p shr 16) and 0xFF) / 255f)
            input.putFloat(((p shr 8) and 0xFF) / 255f)
            input.putFloat((p and 0xFF) / 255f)
        }
        input.rewind()

        val shape = interpreter.getOutputTensor(0).shape()
        val transposed = shape[1] > shape[2]
        val nA = if (transposed) shape[1] else shape[2]
        val nC = if (transposed) shape[2] else shape[1]
        val out = if (transposed) Array(1) { Array(nA) { FloatArray(nC) } } else Array(1) { Array(nC) { FloatArray(nA) } }
        interpreter.run(input, out)

        fun get(c: Int, a: Int): Float = if (transposed) out[0][a][c] else out[0][c][a]

        val cands = ArrayList<Det>()
        for (a in 0 until nA) {
            var best = -1
            var bs = 0f
            for (k in 4 until nC) {
                val v = get(k, a)
                if (v > bs) { bs = v; best = k - 4 }
            }
            if (best < 0 || bs < CONF || best >= Denoms.values.size) continue
            var cx = get(0, a)
            var cy = get(1, a)
            var bw = get(2, a)
            var bh = get(3, a)
            if (cx <= 2f && cy <= 2f && bw <= 2f && bh <= 2f) {
                cx *= SIZE; cy *= SIZE; bw *= SIZE; bh *= SIZE
            }
            val x1 = ((cx - bw / 2f) - padX) / scale
            val y1 = ((cy - bh / 2f) - padY) / scale
            val x2 = ((cx + bw / 2f) - padX) / scale
            val y2 = ((cy + bh / 2f) - padY) / scale
            val r = RectF(
                max(0f, min(x1, w.toFloat())), max(0f, min(y1, h.toFloat())),
                max(0f, min(x2, w.toFloat())), max(0f, min(y2, h.toFloat()))
            )
            if (r.width() < 8f || r.height() < 8f) continue
            cands.add(Det(best, bs, r))
        }

        cands.sortByDescending { it.conf }
        val kept = ArrayList<Det>()
        for (c in cands) {
            var drop = false
            for (k in kept) {
                val i = iou(c.box, k.box)
                if ((c.cls == k.cls && i > 0.45f) || i > 0.8f) { drop = true; break }
            }
            if (!drop) kept.add(c)
            if (kept.size >= 100) break
        }
        return kept
    }

    private fun iou(a: RectF, b: RectF): Float {
        val l = max(a.left, b.left)
        val t = max(a.top, b.top)
        val r = min(a.right, b.right)
        val bt = min(a.bottom, b.bottom)
        val iw = max(0f, r - l)
        val ih = max(0f, bt - t)
        val inter = iw * ih
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        const val SIZE = 640
        const val CONF = 0.45f
    }
}


fun boxIou(a: RectF, b: RectF): Float {
    val l = max(a.left, b.left)
    val t = max(a.top, b.top)
    val r = min(a.right, b.right)
    val bt = min(a.bottom, b.bottom)
    val inter = max(0f, r - l) * max(0f, bt - t)
    val union = a.width() * a.height() + b.width() * b.height() - inter
    return if (union <= 0f) 0f else inter / union
}

data class Obj(val label: String, val conf: Float, val box: RectF)

object CocoAr {
    // 90 خانة بنفس ترتيب خريطة COCO في النموذج، والفارغ = غير مستخدم
    val names = arrayOf(
        "شخص", "دراجة", "سيارة", "موتوسيكل", "طائرة", "أتوبيس", "قطار", "عربية نقل", "مركب", "إشارة مرور",
        "صنبور حريق", "", "علامة وقوف", "عداد انتظار", "مقعد", "طائر", "قطة", "كلب", "حصان", "خروف",
        "بقرة", "فيل", "دب", "حمار وحشي", "زرافة", "", "شنطة ظهر", "شمسية", "", "",
        "شنطة يد", "رباط عنق", "شنطة سفر", "فريسبي", "زلاجات", "لوح تزلج", "كرة", "طائرة ورقية", "مضرب بيسبول", "قفاز بيسبول",
        "لوح تزلج بعجل", "لوح ركمجة", "مضرب تنس", "زجاجة", "", "كأس", "كوب", "شوكة", "سكينة", "معلقة",
        "طبق عميق", "موز", "تفاح", "ساندوتش", "برتقال", "بروكلي", "جزر", "هوت دوج", "بيتزا", "دونات",
        "كيك", "كرسي", "كنبة", "نبات", "سرير", "", "ترابيزة", "", "", "مرحاض",
        "", "تلفزيون", "لاب توب", "ماوس", "ريموت", "كيبورد", "موبايل", "ميكروويف", "فرن", "محمصة",
        "حوض", "ثلاجة", "", "كتاب", "ساعة", "مزهرية", "مقص", "دبدوب", "سشوار", "فرشة أسنان"
    )
}

class ObjectDetector(context: Context) {

    private val interpreter: Interpreter
    private val size: Int

    init {
        val bytes = context.assets.open("objects.tflite").use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes)
        buf.rewind()
        val options = Interpreter.Options()
        options.setNumThreads(4)
        interpreter = Interpreter(buf, options)
        size = interpreter.getInputTensor(0).shape()[1]
    }

    fun detect(src: Bitmap): List<Obj> {
        val scaled = Bitmap.createScaledBitmap(src, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        val input = ByteBuffer.allocateDirect(size * size * 3).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            input.put(((p shr 16) and 0xFF).toByte())
            input.put(((p shr 8) and 0xFF).toByte())
            input.put((p and 0xFF).toByte())
        }
        input.rewind()

        val boxes = Array(1) { Array(25) { FloatArray(4) } }
        val o1 = Array(1) { FloatArray(25) }
        val o2 = Array(1) { FloatArray(25) }
        val cnt = FloatArray(1)
        val outputs = HashMap<Int, Any>()
        outputs[0] = boxes
        outputs[1] = o1
        outputs[2] = o2
        outputs[3] = cnt
        interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), outputs)

        var classes = o1[0]
        var scores = o2[0]
        if (classes.max() <= 1f && scores.max() > 1f) { val t = classes; classes = scores; scores = t }

        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val n = min(cnt[0].toInt(), 25)
        val res = ArrayList<Obj>()
        for (i in 0 until n) {
            if (scores[i] < OBJ_CONF) continue
            val name = CocoAr.names.getOrNull(classes[i].toInt()) ?: continue
            if (name.isEmpty()) continue
            val b = boxes[0][i]
            res.add(Obj(name, scores[i], RectF(b[1] * w, b[0] * h, b[3] * w, b[2] * h)))
        }
        return res
    }

    companion object {
        const val OBJ_CONF = 0.40f
    }
}
