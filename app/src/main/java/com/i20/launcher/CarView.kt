package com.i20.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Choreographer
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.*
import javax.microedition.khronos.opengles.GL10

/** Gökyüzünü, dağları, zemini ve aracı çizer. 30 kare/sn ile sınırlı; görünmüyorken durur.
 * Kalite 2: yüksek model, yansıma, 2x tuval. 1: 1,5x tuval. 0: hafif model, yansımasız, 1x.
 * Büyük tuval ayrı dokuya çizilip yumuşatılarak küçültülür; sistem küçültmesi yumuşatma yapmıyor. */
class CarView(c: Context) : GLSurfaceView(c) {
    private val r = Renderer(c)
    var interactive = true
    private var running = false
    private var last = 0L
    private var touching = false
    private var px = 0f
    private var speed = 0f
    private var touchedAt = Long.MIN_VALUE / 2
    private var clockS = 0f
    /** Bağlanırken araç bize döner ve selektör atar. */
    var flashing = false

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!running) return
            if (t - last < 30_000_000L) { Choreographer.getInstance().postFrameCallback(this); return }
            val dt = if (last == 0L) 0f else ((t - last) / 1e9f).coerceAtMost(0.1f)
            last = t
            r.intro = (r.intro + dt / 2.2f).coerceAtMost(1f)
            val moving = kmh > 4f
            r.drive += ((if (moving) 1f else 0f) - r.drive) * (dt * 1.6f).coerceAtMost(1f)
            r.road = (r.road + kmh / 3.6f * dt) % ROAD_LOOP
            // Kendi kendine dönmez. Parmakla çevrilir, bırakınca birkaç saniye sonra yerine oturur.
            val busy = moving || flashing
            if (!touching) {
                r.angle += speed * dt; speed -= speed * (dt * 3f).coerceAtMost(1f)
                if (busy || t - touchedAt > 6_000_000_000L) {
                    val d = (((if (flashing) FRONT else HOME) - r.angle) % 360f + 540f) % 360f - 180f
                    r.angle += d * (dt * 2.2f).coerceAtMost(1f); if (busy) speed = 0f
                }
            } else touchedAt = t
            // Selektör: iki kısa çakma, sonra bekle
            clockS = if (flashing) clockS + dt else 0f
            val ph = clockS % 2.4f
            val want = if (flashing && (ph in .9f..1.08f || ph in 1.26f..1.50f)) 1f else 0f
            r.flash += (want - r.flash) * (dt * 26f).coerceAtMost(1f)
            r.calm += ((if (flashing) 1f else 0f) - r.calm) * (dt * 3f).coerceAtMost(1f)
            // Sahne durağansa çizme: işlemciyi ve ekran kartını CarPlay'e bırak
            val now = floatArrayOf(r.angle, r.intro, r.flash, r.calm, r.drive, r.road)
            val still = !r.dirty && !touching && now.indices.all { kotlin.math.abs(now[it] - seen[it]) < .004f }
            if (still) { checkAt = 0L; Choreographer.getInstance().postFrameCallbackDelayed(this, 90) }
            else { seen = now; r.dirty = false; requestRender(); watch(t); Choreographer.getInstance().postFrameCallback(this) }
        }
    }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(Msaa)
        preserveEGLContextOnPause = true
        setRenderer(r)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    private var seen = FloatArray(6)
    /** İlk kare ekrana çizilince bir kez çağrılır. */
    var onFirst: (() -> Unit)? = null
    init { r.first = { post { onFirst?.invoke(); onFirst = null } } }
    private fun wake() { if (running) { Choreographer.getInstance().removeFrameCallback(tick); Choreographer.getInstance().postFrameCallback(tick) } }

    /** GPS hızı; tekerlek ve yol çizgileri buna göre akar. */
    var kmh = 0f
    /** Örtü açılırken ana ekrandaki duruşu ve selektör ritmini sürdürür. */
    fun continueFrom(o: CarView) { r.angle = o.r.angle; r.calm = o.r.calm; r.flash = o.r.flash; r.drive = o.r.drive; r.road = o.r.road; clockS = o.clockS; flashing = o.flashing }
    fun playIntro() { r.intro = 0f }

    /** Güneşin yüksekliği (derece) gökyüzünün rengini belirler. */
    fun setSky(night: Boolean, sun: Float) { if (r.night != night || r.sun != sun) { r.night = night; r.sun = sun; r.dirty = true } }

    private var level = -1
    private fun applyQuality() {
        val want = if (Prefs.quality == 0) Prefs.autoQuality else 3 - Prefs.quality
        if (width == 0 || want == level) return
        level = want; r.level = want; r.dirty = true; slow = 0
    }
    fun setPlate(t: String) { val v = if (t.isBlank()) "07 BPE 07" else t; if (r.plate != v) { r.plate = v; r.dirty = true } }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); level = -1; applyQuality() }

    // Otomatik kalite: art arda 4 sn boyunca 20 kareyi bulamazsa bir kademe düş.
    private var slow = 0; private var drawn0 = 0; private var checkAt = 0L
    private fun watch(t: Long) {
        if (checkAt == 0L) { checkAt = t; drawn0 = r.drawn; return }
        val sec = (t - checkAt) / 1e9f
        if (sec < 1f) return
        val fps = (r.drawn - drawn0) / sec
        checkAt = t; drawn0 = r.drawn
        slow = if (fps < 20f && r.intro >= 1f) slow + 1 else 0
        if (slow >= 4 && Prefs.quality == 0 && level > 0) {
            Prefs.autoQuality = level - 1; ZLink.note("Grafik kalitesi düşürüldü: ${fps.toInt()} kare/sn"); applyQuality()
        }
    }

    fun run(on: Boolean) {
        if (on == running) return
        running = on; last = 0L; checkAt = 0L
        if (on) { applyQuality(); r.dirty = true }
        if (on) Choreographer.getInstance().postFrameCallback(tick)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touching = true; px = e.x; speed = 0f; wake() }
            MotionEvent.ACTION_MOVE -> { val d = (e.x - px) * 0.35f; r.angle += d; speed = (d * 30).coerceIn(-240f, 240f); px = e.x }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        return true
    }

    companion object { @Volatile var gpu = ""; const val HOME = 216f; const val FRONT = 262f; const val ROAD_LOOP = 3 * 6.2831855f * 0.32f * 100 }

    private object Msaa : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, d: EGLDisplay): EGLConfig {
            for ((s, z) in listOf(4 to 24, 2 to 24, 0 to 24, 4 to 16, 0 to 16)) {
                val a = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, z,
                    EGL10.EGL_RENDERABLE_TYPE, 4, EGL10.EGL_SAMPLE_BUFFERS, if (s > 0) 1 else 0, EGL10.EGL_SAMPLES, s, EGL10.EGL_NONE)
                val out = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
                if (egl.eglChooseConfig(d, a, out, 1, n) && n[0] > 0) { ZLink.note("Ekran: kenar yumuşatma ${s}x, derinlik $z"); return out[0]!! }
            }
            error("Uygun EGL ayarı yok")
        }
    }

    private class Renderer(val c: Context) : GLSurfaceView.Renderer {
        @Volatile var angle = HOME
        @Volatile var flash = 0f
        @Volatile var calm = 0f
        @Volatile var night = false
        @Volatile var sun = 30f
        @Volatile var intro = 1f
        @Volatile var drive = 0f
        @Volatile var road = 0f
        @Volatile var level = 2
        @Volatile var drawn = 0
        /** Yeniden çizmek gerekiyor. */
        @Volatile var dirty = true
        var first: (() -> Unit)? = null
        private class Chunk(val blend: Boolean, val vbo: Int, val ibo: Int, val count: Int)
        private var hi = emptyList<Chunk>(); private var lo = emptyList<Chunk>()
        private var car = 0; private var flat = 0; private var quad = 0
        private val loc = HashMap<String, Int>()
        private val proj = FloatArray(16); private val view = FloatArray(16); private val model = FloatArray(16)
        private val pv = FloatArray(16); private val mvp = FloatArray(16); private val eye = FloatArray(3)
        private var aspect = 1.78f; private var far = 0f
        @Volatile var plate = "07 BPE 07"
        private var plateDrawn: String? = null; private var plateTex = 0; private var plateBuf = 0; private var tag = 0
        private var post = 0; private var glow = 0
        private var w = 0; private var h = 0; private var fw = 0; private var fh = 0; private var ss = 0f
        private var fbo = 0; private var fboTex = 0; private var fboDepth = 0

        override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
            gpu = GLES20.glGetString(GLES20.GL_RENDERER) ?: ""
            loc.clear(); hi = emptyList(); fbo = 0; ss = 0f; plateDrawn = null; plateTex = 0
            tag = program(TAG_V, SKY + TAG_F); post = program(FLAT_V, POST_F); glow = program(GLOW_V, GLOW_F)
            car = program(CAR_V, CAR_F); flat = program(FLAT_V, SKY + FLAT_F)
            lo = load("car_lo.bin")
            // Ön ve arka plaka köşeleri: konum xyz, doku uv (52x11 cm) - Fiesta Mk6
            val f = floatArrayOf(
                1.95f, .10f, .24f, 0f, 1f,  1.95f, .10f, -.24f, 1f, 1f,  1.95f, .20f, .24f, 0f, 0f,  1.95f, .20f, -.24f, 1f, 0f,
               -1.95f, .26f, -.24f, 0f, 1f, -1.95f, .26f, .24f, 1f, 1f, -1.93f, .36f, -.24f, 0f, 0f, -1.93f, .36f, .24f, 1f, 0f
            )
            val fb = ByteBuffer.allocate(f.size * 4).order(ByteOrder.nativeOrder()); f.forEach { fb.putFloat(it) }
            plateBuf = buffer(GLES20.GL_ARRAY_BUFFER, fb.array())
            val q = ByteBuffer.allocate(32).order(ByteOrder.nativeOrder())
            floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f).forEach { q.putFloat(it) }
            quad = buffer(GLES20.GL_ARRAY_BUFFER, q.array())
            GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }

        private fun load(f: String) = Meshes.get(c, f).map { Chunk(it.blend, buffer(GLES20.GL_ARRAY_BUFFER, it.v), buffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, it.x), it.count) }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            this.w = w; this.h = h; ss = 0f; dirty = true; aspect = w.toFloat() / h
            Matrix.perspectiveM(proj, 0, 29f, aspect, 3f, 24f)
            proj[8] = -0.27f; proj[9] = -0.03f // araç sağda, alt barın üstünde
        }

        /** Büyük tuvali kurar; kurulamazsa doğrudan ekrana çizer. */
        private fun target(k: Float) {
            if (k == ss) return
            ss = k
            if (fbo != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0); GLES20.glDeleteTextures(1, intArrayOf(fboTex), 0); GLES20.glDeleteRenderbuffers(1, intArrayOf(fboDepth), 0); fbo = 0 }
            fw = w; fh = h
            if (k <= 1f) return
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0); fboTex = id[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, (w * k).toInt(), (h * k).toInt(), 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            params(GLES20.GL_LINEAR)
            GLES20.glGenRenderbuffers(1, id, 0); fboDepth = id[0]
            GLES20.glGenFramebuffers(1, id, 0); fbo = id[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0)
            for (d in intArrayOf(0x81A6 /* DEPTH24 */, GLES20.GL_DEPTH_COMPONENT16)) {
                GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, fboDepth)
                GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, d, (w * k).toInt(), (h * k).toInt())
                GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, fboDepth)
                while (GLES20.glGetError() != 0) { /* desteklenmeyen derinlik biçimi */ }
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { fw = (w * k).toInt(); fh = (h * k).toInt(); break }
            }
            if (fw == w) { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0); GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0); fbo = 0 }
        }

        private fun params(min: Int) {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, min)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        /** Türk plakası: beyaz zemin, siyah çerçeve, solda mavi TR şeridi. */
        private fun plateTexture(t: String) {
            val b = android.graphics.Bitmap.createBitmap(1024, 256, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            fun box(l: Float, color: Int, rad: Float) { p.color = color; c.drawRoundRect(l, l, 1024 - l, 256 - l, rad, rad, p) }
            c.drawColor(0xFFF4F5F6.toInt()); box(5f, 0xFF111214.toInt(), 26f); box(13f, 0xFFF7F8F9.toInt(), 20f)
            p.color = 0xFF0B3FA8.toInt(); c.drawRoundRect(13f, 14f, 106f, 242f, 20f, 20f, p); c.drawRect(60f, 14f, 106f, 242f, p)
            p.color = -1; p.textAlign = android.graphics.Paint.Align.CENTER; p.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            p.textSize = 52f; c.drawText("TR", 59f, 222f, p)
            p.color = 0xFF101113.toInt(); p.typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD); p.textSize = 226f
            val tw = p.measureText(t); p.textScaleX = (850f / tw).coerceAtMost(1.08f)
            c.drawText(t, 560f, 209f, p)
            if (plateTex == 0) { val id = IntArray(1); GLES20.glGenTextures(1, id, 0); plateTex = id[0] }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, plateTex)
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); b.recycle()
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D); params(GLES20.GL_LINEAR_MIPMAP_LINEAR)
        }

        /** drawCar'dan hemen sonra: model ve mvp aynı kalır. */
        private fun drawPlates() {
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glUseProgram(tag); sky(tag)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, plateTex)
            GLES20.glUniformMatrix4fv(u(tag, "mvp"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(u(tag, "model"), 1, false, model, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, plateBuf)
            GLES20.glEnableVertexAttribArray(0); GLES20.glEnableVertexAttribArray(3)
            GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 20, 0); GLES20.glVertexAttribPointer(3, 2, GLES20.GL_FLOAT, false, 20, 12)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 4, 4)
            GLES20.glDisableVertexAttribArray(3)
        }

        private val v4 = FloatArray(4); private val o4 = FloatArray(4)
        /** Mercek önünde ışık halesi. Bakış açısından uzaklaşınca söner. */
        private fun flare(x: Float, y: Float, z: Float, dir: Float, size: Float, cr: Float, cg: Float, cb: Float, k: Float) {
            v4[0] = x; v4[1] = y; v4[2] = z; v4[3] = 1f
            Matrix.multiplyMV(o4, 0, model, 0, v4, 0)
            val dx = eye[0] - o4[0]; val dy = eye[1] - o4[1]; val dz = eye[2] - o4[2]; val l = Math.sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
            // Lamba biraz da yana bakar
            val side = if (z > 0) .35f else -.35f
            val face = ((model[0] * dir + model[8] * side) * dx + (model[2] * dir + model[10] * side) * dz) / l
            val a = k * ((face - .12f) / .75f).coerceIn(0f, 1f)
            if (a <= 0f) return
            Matrix.multiplyMV(o4, 0, mvp, 0, v4, 0)
            val sy = size * proj[5] / o4[3]
            GLES20.glUniform4f(u(glow, "at"), o4[0] / o4[3], o4[1] / o4[3], sy / aspect, sy)
            GLES20.glUniform4f(u(glow, "c"), cr, cg, cb, a)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        private fun flares(lamp: Float, n: Float) {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
            GLES20.glUseProgram(glow)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quad); GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0)
            val drl = .22f + .38f * n
            for (z in floatArrayOf(.60f, -.60f)) {
                if (lamp > 0f) flare(1.75f, .42f, z, 1f, .52f + .60f * flash, 1f, .97f, .90f, lamp * (1f + .5f * flash))
                flare(1.80f, .38f, z, 1f, .20f, .90f, .95f, 1f, drl * intro)
                if (lamp > 0f) flare(-1.80f, .62f, z * 1.02f, -1f, .36f, 1f, .10f, .08f, lamp * .75f)
            }
            GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }

        private fun u(p: Int, s: String) = loc.getOrPut("$p$s") { GLES20.glGetUniformLocation(p, s) }

        private fun ground(mode: Float, a: Float, sx: Float, sz: Float) {
            Matrix.setRotateM(model, 0, a, 0f, 1f, 0f)
            Matrix.scaleM(model, 0, sx, 1f, sz)
            Matrix.rotateM(model, 0, -90f, 1f, 0f, 0f)
            Matrix.multiplyMM(mvp, 0, pv, 0, model, 0)
            GLES20.glUniform1f(u(flat, "mode"), mode)
            GLES20.glUniformMatrix4fv(u(flat, "m"), 1, false, mvp, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun useFlat() {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(flat)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quad)
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0)
            sky(flat)
        }
        private fun sky(p: Int) {
            GLES20.glUniform1f(u(p, "night"), if (night) 1f else 0f)
            val dusk = if (night) .30f + .70f * ((sun + 14f) / 13f).coerceIn(0f, 1f) else ((14f - sun) / 14f).coerceIn(0f, 1f) * .85f
            GLES20.glUniform1f(u(p, "dusk"), dusk)
        }
        private fun screen(mode: Float) {
            Matrix.setIdentityM(mvp, 0)
            GLES20.glUniform1f(u(flat, "mode"), mode)
            GLES20.glUniformMatrix4fv(u(flat, "m"), 1, false, mvp, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun drawCar(mesh: List<Chunk>, a: Float, lamp: Float, mirror: Boolean) {
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(car); sky(car)
            Matrix.setIdentityM(model, 0)
            if (mirror) Matrix.scaleM(model, 0, 1f, -1f, 1f)
            Matrix.rotateM(model, 0, a, 0f, 1f, 0f)
            Matrix.multiplyMM(mvp, 0, pv, 0, model, 0)
            GLES20.glUniformMatrix4fv(u(car, "mvp"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(u(car, "model"), 1, false, model, 0)
            GLES20.glUniform3fv(u(car, "eye"), 1, eye, 0)
            GLES20.glUniform1f(u(car, "lamp"), lamp)
            GLES20.glUniform1f(u(car, "spin"), -(road / .32f) % 6.2831855f)
            for (i in 0..3) GLES20.glEnableVertexAttribArray(i)
            for (ch in mesh) {
                if (ch.blend) GLES20.glEnable(GLES20.GL_BLEND) else GLES20.glDisable(GLES20.GL_BLEND)
                GLES20.glDepthMask(!ch.blend)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ch.vbo)
                GLES20.glVertexAttribPointer(0, 3, GLES20.GL_SHORT, false, STRIDE, 0)
                GLES20.glVertexAttribPointer(1, 4, GLES20.GL_BYTE, true, STRIDE, 8)
                GLES20.glVertexAttribPointer(2, 4, GLES20.GL_UNSIGNED_BYTE, true, STRIDE, 12)
                GLES20.glVertexAttribPointer(3, 4, GLES20.GL_UNSIGNED_BYTE, false, STRIDE, 16)
                GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ch.ibo)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, ch.count, GLES20.GL_UNSIGNED_SHORT, 0)
            }
            for (i in 1..3) GLES20.glDisableVertexAttribArray(i)
            GLES20.glDepthMask(true)
        }

        override fun onDrawFrame(gl: GL10?) {
            // Ayrıntılı model hazır değilse hafifiyle başla
            if (level > 0 && hi.isEmpty()) { if (Meshes.ready(c, "car_hi.bin")) hi = load("car_hi.bin") else dirty = true }
            if (plate != plateDrawn) { plateDrawn = plate; plateTexture(plate) }
            target(if (level == 2) 2f else if (level == 1) 1.5f else 1f)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo); GLES20.glViewport(0, 0, fw, fh)
            val mesh = if (level > 0 && hi.isNotEmpty()) hi else lo
            val n = if (night) 1f else 0f
            val t = 1f - (1f - intro) * (1f - intro) * (1f - intro)
            val a = angle - (1f - t) * 40f
            // Farlar: gece hep, gündüz yalnızca açılışta kısa bir selam
            val lamp = maxOf(n * ((intro - .35f) / .2f).coerceIn(0f, 1f), if (intro > .35f && intro < .75f) 1f else 0f).let { maxOf(it * (1f - .55f * calm), flash) }
            eye[0] = 0f; eye[1] = 1.32f - (1f - t) * .6f; eye[2] = 8.1f - (1f - t) * 2.2f
            Matrix.setLookAtM(view, 0, eye[0], eye[1], eye[2], 0f, 0.72f, 0f, 0f, 1f, 0f)
            Matrix.multiplyMM(pv, 0, proj, 0, view, 0)
            val horizon = (eye[1] - .72f) / eye[2] * proj[5] - proj[9]
            far = (far + drive * .00035f) % 1000f

            GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT or GLES20.GL_COLOR_BUFFER_BIT)
            useFlat(); GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glUniform1f(u(flat, "hz"), horizon); GLES20.glUniform1f(u(flat, "asp"), aspect); GLES20.glUniform1f(u(flat, "far"), far)
            screen(0f)
            if (level > 0) { // Islak zemin yansıması: ters araç, üstünü yarı saydam zemin örter
                drawCar(lo, a, lamp, true); drawPlates()
                GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
                useFlat(); GLES20.glEnable(GLES20.GL_BLEND); screen(4f)
            }
            GLES20.glEnable(GLES20.GL_BLEND)
            if (drive > .01f) {
                GLES20.glUniform1f(u(flat, "k"), drive); GLES20.glUniform1f(u(flat, "road"), road % 3f)
                ground(2f, a, 9f, 2.4f)
            }
            if (lamp > 0f) { GLES20.glUniform1f(u(flat, "k"), lamp * n * (1f + .8f * flash) + flash * .35f * (1f - n)); ground(3f, a, 7f, 2.6f) }
            ground(1f, a, 2.5f, 1.25f)
            drawCar(mesh, a, lamp, false); drawPlates()
            flares(lamp, n)
            if (fbo != 0) { // yumuşatarak küçült
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0); GLES20.glViewport(0, 0, w, h)
                GLES20.glDisable(GLES20.GL_BLEND)
                GLES20.glUseProgram(post); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
                Matrix.setIdentityM(mvp, 0); GLES20.glUniformMatrix4fv(u(post, "m"), 1, false, mvp, 0)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            drawn++; first?.let { it(); first = null }
        }

        private fun buffer(target: Int, b: ByteArray) = buffer(target, ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).apply { put(b); position(0) })
        private fun buffer(target: Int, b: ByteBuffer): Int {
            val id = IntArray(1); GLES20.glGenBuffers(1, id, 0)
            GLES20.glBindBuffer(target, id[0])
            GLES20.glBufferData(target, b.capacity(), b.duplicate().apply { position(0) }, GLES20.GL_STATIC_DRAW)
            return id[0]
        }

        private fun program(v: String, f: String): Int {
            val p = GLES20.glCreateProgram()
            for ((t, s) in listOf(GLES20.GL_VERTEX_SHADER to v, GLES20.GL_FRAGMENT_SHADER to f)) {
                val h = GLES20.glCreateShader(t); GLES20.glShaderSource(h, s); GLES20.glCompileShader(h)
                val ok = IntArray(1); GLES20.glGetShaderiv(h, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { GLES20.glGetShaderInfoLog(h) }
                GLES20.glAttachShader(p, h)
            }
            listOf("pos", "nor", "col", "prop").forEachIndexed { i, s -> GLES20.glBindAttribLocation(p, i, s) }
            GLES20.glLinkProgram(p); return p
        }

        companion object {
            /** Köşe biçimi: tools/convert_car.mjs */
            const val STRIDE = 20
            /** Gökyüzü; hem arka plan hem araçtaki yansıma aynı renklerden gelir. e: ufuktan yükseklik 0..1 */
            const val SKY = """
                precision highp float;
                uniform float night; uniform float dusk;
                vec3 skyc(float e){
                  vec3 dt=mix(vec3(.30,.50,.72),vec3(.36,.45,.66),dusk), dm=mix(vec3(.58,.73,.86),vec3(.78,.70,.74),dusk), dh=mix(vec3(.88,.92,.94),vec3(1.,.80,.62),dusk);
                  vec3 nt=mix(vec3(.018,.026,.058),vec3(.045,.060,.135),dusk), nm=mix(vec3(.050,.066,.128),vec3(.215,.155,.300),dusk), nh=mix(vec3(.130,.140,.225),vec3(.900,.430,.290),dusk);
                  vec3 t=mix(dt,nt,night), m=mix(dm,nm,night), h=mix(dh,nh,night);
                  return mix(mix(h,m,smoothstep(0.,.34,e)),t,smoothstep(.22,1.,e));
                }
                vec3 floorc(float d){ // d: 0 ufuk, 1 en yakın
                  vec3 a=mix(mix(vec3(.66,.70,.73),vec3(.70,.62,.58),dusk),mix(vec3(.060,.068,.100),vec3(.200,.130,.150),dusk),night);
                  vec3 b=mix(vec3(.50,.54,.58),vec3(.030,.034,.050),night);
                  return mix(a,b,smoothstep(0.,.75,d));
                }
                """
            const val CAR_V = """
                attribute vec3 pos; attribute vec4 nor; attribute vec4 col; attribute vec4 prop;
                uniform mat4 mvp; uniform mat4 model; uniform float spin;
                varying vec3 N; varying vec3 W; varying vec4 C; varying vec4 A;
                void main(){
                  vec3 p=pos/12000.; vec3 n=nor.xyz;
                  if(prop.z>.5){ // tekerlek: ön ve arka aks merkezi
                    vec2 o=vec2(prop.z<1.5?1.215:-1.355,.32); float c=cos(spin),s=sin(spin); mat2 r=mat2(c,s,-s,c);
                    p.xy=r*(p.xy-o)+o; n.xy=r*n.xy; }
                  N=mat3(model)*n; W=(model*vec4(p,1.)).xyz; C=vec4(col.rgb,col.a*2.); A=vec4(prop.x/255.,prop.y,prop.w/255.,nor.w);
                  gl_Position=mvp*vec4(p,1.); }"""
            const val CAR_F = SKY + """
                varying vec3 N; varying vec3 W; varying vec4 C; varying vec4 A;
                uniform vec3 eye; uniform float lamp;
                vec3 env(vec3 r){
                  float e=r.y+.04*sin(r.x*3.)+.02*sin(r.x*7.+1.);
                  vec3 s=skyc(clamp(e,0.,1.)*.9);
                  // tepede geniş, yumuşak ışık paneli
                  float p=smoothstep(.45,.62,r.y)*smoothstep(1.02,.84,r.y);
                  s+=p*mix(vec3(.55),vec3(.42,.45,.55),night);
                  // yanlarda uzun ışık şeridi: gövde kıvrımlarını belirginleştirir
                  float q=smoothstep(.03,.12,e)*smoothstep(.42,.20,e);
                  s+=q*mix(vec3(.10),vec3(.46,.46,.50),night);
                  vec3 g=floorc(clamp(-r.y*1.6,0.,1.))*.8;
                  return mix(g,s,smoothstep(-.035,.035,e));
                }
                void main(){
                  vec3 n=normalize(N); vec3 v=normalize(eye-W); if(dot(n,v)<0.) n=-n;
                  vec3 r=reflect(-v,n); float ao=A.w; float nv=max(dot(n,v),0.);
                  vec3 sd=normalize(vec3(-.50,.55,.67));
                  vec3 sunc=mix(mix(vec3(.62,.60,.57),vec3(.72,.55,.42),dusk),mix(vec3(.58,.60,.64),vec3(.74,.69,.66),dusk),night);
                  vec3 amb=mix(floorc(.3)*.75,skyc(.45)*mix(.72,1.5,night)+mix(.10,.12,night),.5+.5*n.y);
                  amb=mix(vec3(dot(amb,vec3(.3,.5,.2))),amb,mix(.8,.22,night))*mix(.86,.80,night); // beyaz boya beyaz kalsın
                  vec3 rim=mix(vec3(0.),skyc(.02)*.35,night)*pow(1.-nv,2.);
                  vec3 light=amb*ao+sunc*max(dot(n,sd),0.)*(.35+.65*ao);
                  float metal=A.z; float gloss=min(C.a,1.6);
                  float f=(.085+.72*pow(1.-nv,4.))*gloss;
                  float occ=mix(.25,1.,smoothstep(.15,.75,ao));
                  vec3 e=env(r); e=mix(e,vec3(dot(e,vec3(.33))),.35*(1.-metal)+.45*metal);
                  vec3 c=C.rgb*light*(1.-.75*metal)+e*(f+metal*C.rgb*.95)*occ+rim*gloss*.5*occ;
                  c+=pow(max(dot(r,sd),0.),180.)*gloss*sunc*1.4*occ;
                  c=c/(1.+max(c-.80,0.)*.9); // parlak yerler patlamasın
                  // 1 mercek, 2 stop, 3 gündüz ledi
                  if(A.y>2.5) c+=vec3(.80,.86,.95)*mix(.55,1.,night);
                  else if(A.y>1.5) c=c*(1.-.3*lamp)+lamp*vec3(.62,.012,.010)*(.18+.82*pow(nv,2.5));
                  else if(A.y>.5) c+=lamp*vec3(1.1,1.08,1.02);
                  gl_FragColor=vec4(c,clamp(A.x+f*.8,0.,1.));
                }"""
            const val TAG_V = """
                attribute vec3 pos; attribute vec2 prop; uniform mat4 mvp; uniform mat4 model; varying vec2 T; varying vec3 N;
                void main(){ T=prop; N=mat3(model)*vec3(sign(pos.x),0.,0.); gl_Position=mvp*vec4(pos,1.); }"""
            const val TAG_F = """
                varying vec2 T; varying vec3 N; uniform sampler2D tex;
                void main(){ float k=max(dot(normalize(N),normalize(vec3(-.35,.3,.85))),0.);
                  gl_FragColor=vec4(texture2D(tex,T).rgb*mix(.62+.36*k,.42+.46*k,night),1.); }"""
            const val GLOW_V = """
                attribute vec2 pos; uniform vec4 at; varying vec2 P;
                void main(){ P=pos; gl_Position=vec4(at.xy+pos*at.zw,0.,1.); }"""
            const val GLOW_F = """
                precision highp float; varying vec2 P; uniform vec4 c;
                void main(){ float d=length(P); float e=max(1.-d,0.);
                  float g=pow(e,3.)*.42+pow(e,14.)*.95; // geniş hale ve parlak çekirdek
                  float s=pow(max(1.-abs(P.y)*14.,0.),2.)*pow(max(1.-abs(P.x),0.),2.)*.30; // ince yatay ışık
                  gl_FragColor=vec4(mix(c.rgb,vec3(1.)*max(c.r,c.b)*step(.5,c.g)+c.rgb*step(c.g,.5),pow(e,10.)),(g+s)*c.a); }"""
            const val POST_F = """
                precision mediump float; varying highp vec2 P; uniform sampler2D tex;
                void main(){ gl_FragColor=vec4(texture2D(tex,P*.5+.5).rgb,1.); }"""
            const val FLAT_V = """
                attribute vec2 pos; uniform mat4 m; varying highp vec2 P;
                void main(){ P=pos; gl_Position=m*vec4(pos,0.,1.); }"""
            const val FLAT_F = """
                varying vec2 P; uniform float mode; uniform float k; uniform float road;
                uniform float hz; uniform float asp; uniform float far;
                float ridge(float x,float s){ return .5*sin(x*1.7+s)+.27*sin(x*3.9+s*2.3)+.13*sin(x*8.3+s*4.1)+.06*sin(x*17.+s)+.03*sin(x*37.+s*3.); }
                float hash(vec2 p){ return fract(sin(dot(p,vec2(12.9898,78.233)))*43758.5453); }
                vec3 ground0(float d){ return mix(mix(skyc(0.),floorc(0.),.5),floorc(d),mix(1.,smoothstep(0.,.10,d),.75)); } // ufukta pusla gökyüzüne karışır
                float pool(){ float d=length((P-vec2(.27,-.40))*vec2(.85,1.5)); return smoothstep(1.1,0.,d); }
                void main(){
                  if(mode>3.5){ // yansımanın üstünü örten zemin
                    float d=(hz-P.y)/(1.+hz); if(d<0.) discard;
                    vec3 c=ground0(d)+pool()*mix(vec3(.09),vec3(.045,.050,.070),night);
                    gl_FragColor=vec4(c,mix(.86,.985,smoothstep(.42,.95,d))); return; }
                  if(mode>2.5){ // far ışığı, aracın önünde (+x)
                    float x=P.x*7.-1.7; float w=.42+x*.28; float e=smoothstep(w,w*.2,abs(abs(P.y*2.6)-.45));
                    float a=step(0.,x)*e*smoothstep(4.9,0.,x)*smoothstep(0.,1.2,x)*.36*k;
                    gl_FragColor=vec4(1.,.96,.88,a); return; }
                  if(mode>1.5){ // akan yol çizgileri
                    float l=smoothstep(.05,.025,abs(abs(P.y*2.4)-1.75)); float d=fract((P.x*9.+road)/3.);
                    float a=l*smoothstep(0.,.03,d)*smoothstep(.53,.5,d)*smoothstep(1.,.35,abs(P.x))*k;
                    gl_FragColor=vec4(mix(vec3(1.),vec3(.80,.80,.86),night),a*mix(.85,.5,night)); return; }
                  if(mode>.5){ float d=length(P*vec2(1.,1.)); float a=smoothstep(1.,.30,d);
                    gl_FragColor=vec4(mix(vec3(.10,.12,.15),vec3(0.),night),a*mix(.80,.92,night)); return; }
                  float y=P.y-hz; vec3 c;
                  float px=P.x*asp;
                  if(y>0.){
                    float e=y/(1.-hz); c=skyc(e);
                    float sx=length(vec2((P.x-.45)*.9,y*1.5)); // güneşin battığı yer
                    c+=dusk*mix(vec3(.10,.07,.02),vec3(.34,.13,.05),night)*smoothstep(.9,0.,sx);
                    if(night>.5){ vec2 g=vec2(px,y)*52.; vec2 id=floor(g); float h=hash(id);
                      float st=smoothstep(.10,.0,length(fract(g)-.5-.3*(vec2(hash(id+3.),hash(id+7.))-.5)))*step(.93,h);
                      c+=st*(h-.90)*6.*smoothstep(.25,.8,e)*(1.-.7*dusk); }
                    // Dağ sıraları: uzaktaki pusun içinde kaybolur
                    vec3 hz0=skyc(.0); vec3 dark=mix(vec3(.36,.45,.55),vec3(.030,.036,.066),night);
                    float aa=.004;
                    float lf=mix(.45,1.,smoothstep(-1.,-.25,P.x)); // saatin arkası sakin
                    float r1=(.215+.080*ridge(px*1.25+far*.4,2.1))*lf, r2=(.135+.062*ridge(px*1.9+far,5.3))*lf, r3=.055+.034*ridge(px*3.1+far*2.2,8.7);
                    c=mix(c,mix(hz0,dark,.30)*mix(1.,.90,night),smoothstep(aa,-aa,y-r1)*.80);
                    c=mix(c,mix(hz0,dark,.55),smoothstep(aa,-aa,y-r2)*.92);
                    c=mix(c,mix(hz0,dark,.80),smoothstep(aa,-aa,y-r3));
                    c=mix(c,mix(hz0,floorc(0.),.5),smoothstep(.09,0.,y)*.75);
                  } else { float d=-y/(1.+hz); c=ground0(d)+pool()*mix(vec3(.09),vec3(.045,.050,.070),night); }
                  c+=(hash(gl_FragCoord.xy)-.5)/200.;
                  gl_FragColor=vec4(c,1.);
                }"""
        }
    }
}
