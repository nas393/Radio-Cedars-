package com.mawja.radio

import android.content.Intent
import android.graphics.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.model.*
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.car.app.hardware.info.Speed as CarSpeed

/** A second car app that draws the salon full screen on the car display. */
class CarSalonService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCreateSession(): Session = SalonSession()
}

class SalonSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val pc = PlayerConn(carContext)
        val r = SalonRenderer(carContext, pc)
        val screen = SalonCarScreen(carContext, pc, r)
        r.onPlayingChanged = { screen.invalidate() }
        r.open = { screen.open(it) }
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(r)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { Sky.refresh(carContext) } }
        listenSpeed(r)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { r.stop(); pc.release() }
        })
        return screen
    }

    /** The car's own speedometer reading; the phone's GPS is the fallback. */
    private fun listenSpeed(r: SalonRenderer) {
        val add = {
            carContext.getCarService(CarHardwareManager::class.java).carInfo
                .addSpeedListener(ContextCompat.getMainExecutor(carContext)) { s: CarSpeed ->
                    val v = s.displaySpeedMetersPerSecond
                    r.carKmh = if (v.status == CarValue.STATUS_SUCCESS) v.value?.let { (it * 3.6f).roundToInt() } else null
                }
        }
        runCatching { add() }.onFailure {
            runCatching {
                carContext.requestPermissions(listOf("com.google.android.gms.permission.CAR_SPEED")) { granted, _ -> if (granted.isNotEmpty()) runCatching { add() } }
            }
        }
        runCatching { startSpeed(carContext) }
    }
}

private fun CarContext.icon(id: Int) = CarIcon.Builder(IconCompat.createWithResource(this, id)).build()
private fun CarContext.act(id: Int, f: () -> Unit) = Action.Builder().setIcon(icon(id)).setOnClickListener { f() }.build()
private fun CarContext.limit() = runCatching { getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST) }.getOrDefault(6)
private fun CarContext.toast(id: Int) = CarToast.makeText(this, getString(id), CarToast.LENGTH_LONG).show()

class SalonCarScreen(cc: CarContext, private val pc: PlayerConn, private val r: SalonRenderer) : Screen(cc) {
    fun open(k: String) {
        when (k) {
            "radio", "tuner" -> screenManager.push(MenuScreen(carContext, pc))
            "cassettes" -> screenManager.push(StationsScreen(carContext, pc, carContext.getString(R.string.cassettes)) { Store.favs() })
            "news" -> screenManager.push(NewsScreen(carContext, pc))
            "window" -> screenManager.push(WeatherScreen(carContext))
            "tv" -> carContext.toast(R.string.tv_phone)
            "photos" -> carContext.toast(R.string.photos_phone)
            "lamp" -> { Store.setB("lamp", !Store.b("lamp", true)); r.kick() }
        }
    }

    init { lifecycleScope.launch { if (!Lock.open) { while (!Lock.open) delay(2000); invalidate() } } }

    override fun onGetTemplate(): Template {
        if (!Lock.open) return MessageTemplate.Builder(carContext.getString(R.string.lock_car))
            .setTitle(carContext.getString(R.string.app_name)).setHeaderAction(Action.APP_ICON).build()
        val strip = ActionStrip.Builder()
            .addAction(carContext.act(R.drawable.ic_list) { open("radio") })
            .addAction(carContext.act(R.drawable.ic_prev) { Crackle.play(); pc.prev() })
            .addAction(carContext.act(if (pc.playing) R.drawable.ic_pause else R.drawable.ic_play) { pc.toggle(); r.kick() })
            .addAction(carContext.act(R.drawable.ic_next) { Crackle.play(); pc.next() })
            .build()
        val map = ActionStrip.Builder().addAction(Action.PAN)
            .addAction(carContext.act(R.drawable.ic_heart) {
                pc.station?.let { Store.toggleFav(it); CarToast.makeText(carContext, (if (Store.isFav(it.id)) "♥ " else "♡ ") + it.name, CarToast.LENGTH_SHORT).show() }
            }).build()
        @Suppress("DEPRECATION")
        return NavigationTemplate.Builder().setActionStrip(strip).setMapActionStrip(map).build()
    }
}

class MenuScreen(cc: CarContext, private val pc: PlayerConn) : Screen(cc) {
    override fun onGetTemplate(): Template {
        fun row(t: String, f: () -> Unit) = Row.Builder().setTitle(t).setBrowsable(true).setOnClickListener { f() }.build()
        fun list(t: Int, load: suspend () -> List<Station>) = row(carContext.getString(t)) { screenManager.push(StationsScreen(carContext, pc, carContext.getString(t), load)) }
        val items = ItemList.Builder()
            .addItem(list(R.string.favorites) { Store.favs() })
            .addItem(list(R.string.lebanon) { Repo.byCountry("LB") })
            .addItem(list(R.string.recent) { Store.recents() })
            .addItem(list(R.string.featured) { Repo.featured() })
            .addItem(row(carContext.getString(R.string.news)) { screenManager.push(NewsScreen(carContext, pc)) })
            .addItem(row(carContext.getString(R.string.weather_l)) { screenManager.push(WeatherScreen(carContext)) })
            .build()
        @Suppress("DEPRECATION")
        return ListTemplate.Builder().setTitle(carContext.getString(R.string.radio_l)).setHeaderAction(Action.BACK).setSingleList(items).build()
    }
}

class StationsScreen(cc: CarContext, private val pc: PlayerConn, private val title: String, load: suspend () -> List<Station>) : Screen(cc) {
    private var list: List<Station>? = null
    init { lifecycleScope.launch { list = runCatching { load() }.getOrDefault(emptyList()); invalidate() } }

    override fun onGetTemplate(): Template {
        val b = ListTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK)
        val l = list ?: return b.setLoading(true).build()
        val items = ItemList.Builder()
        if (l.isEmpty()) items.setNoItemsMessage(carContext.getString(R.string.empty))
        l.take(carContext.limit()).forEach { s ->
            items.addItem(Row.Builder().setTitle(s.name.ifBlank { "—" }).addText("${flag(s.cc)} ${s.country}".trim().ifBlank { " " })
                .setOnClickListener { Crackle.play(); pc.play(l, s); screenManager.popToRoot() }.build())
        }
        @Suppress("DEPRECATION")
        return b.setSingleList(items.build()).build()
    }
}

class NewsScreen(cc: CarContext, private val pc: PlayerConn) : Screen(cc) {
    private var list: List<Repo.Headline>? = null
    init { lifecycleScope.launch { list = runCatching { Repo.headlines() }.getOrDefault(emptyList()); invalidate() } }

    override fun onGetTemplate(): Template {
        val b = ListTemplate.Builder().setTitle(carContext.getString(R.string.news)).setHeaderAction(Action.BACK)
        val l = list ?: return b.setLoading(true).build()
        val items = ItemList.Builder()
            .addItem(Row.Builder().setTitle("🔊 " + carContext.getString(R.string.read_aloud)).setOnClickListener { pc.news(); screenManager.popToRoot() }.build())
        l.take(carContext.limit() - 1).forEach { h -> items.addItem(Row.Builder().setTitle(h.title).addText(h.source.ifBlank { " " }).build()) }
        @Suppress("DEPRECATION")
        return b.setSingleList(items.build()).build()
    }
}

class WeatherScreen(cc: CarContext) : Screen(cc) {
    private var beirut: Weather? = null
    init { lifecycleScope.launch { beirut = runCatching { Repo.weather(PlaybackService.LEB) }.getOrNull(); invalidate() } }

    override fun onGetTemplate(): Template {
        val w = Sky.weather
        val msg = listOfNotNull(w?.let { "${it.icon} ${it.temp}° ${it.place}" }, beirut?.let { "🇱🇧 ${it.place} ${it.icon} ${it.temp}°" })
            .joinToString("\n").ifBlank { "…" }
        return MessageTemplate.Builder(msg).setTitle(carContext.getString(R.string.weather_l)).setHeaderAction(Action.BACK).build()
    }
}

/** Draws the salon on the car's screen: the room, your frames, the weather in the window, the dots, the widgets and the tuner. */
class SalonRenderer(private val cc: CarContext, private val pc: PlayerConn) : SurfaceCallback {
    var onPlayingChanged: () -> Unit = {}
    var open: (String) -> Unit = {}
    @Volatile var carKmh: Int? = null
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("salon").apply { start() }
    private val h = Handler(thread.looper)
    @Volatile private var surface: SurfaceContainer? = null
    @Volatile private var visible = Rect()
    private var room: Bitmap? = null
    private var roomKey = ""
    private val photos = HashMap<String, Bitmap?>()
    // NaN = not moved yet, so the room opens centred on the radio
    @Volatile private var scrollX = Float.NaN
    @Volatile private var scrollY = Float.NaN
    private var offX = 0f
    private var offY = 0f
    private var roomW = 0f
    private var roomH = 0f
    private var roomRetryAt = 0L
    private var tuner = RectF(); private var power = RectF()
    private var focus: String? = null
    private var focusAt = 0L
    private var wasPlaying = false
    private var dp = 2f
    @Volatile private var ui = 2f // dp, scaled to the free area of this car screen

    private val tick = object : Runnable {
        override fun run() { render(); h.postDelayed(this, 1000) }
    }

    fun kick() { h.post { render() } }
    fun stop() { h.removeCallbacksAndMessages(null); thread.quitSafely() }

    override fun onSurfaceAvailable(c: SurfaceContainer) {
        surface = c; dp = c.dpi.coerceAtLeast(80) / 160f; ui = dp; visible = Rect(0, 0, c.width, c.height)
        h.post { scrollX = Float.NaN; scrollY = Float.NaN } // new size (split screen, full screen): centre again
        h.removeCallbacks(tick); h.post(tick)
    }
    override fun onVisibleAreaChanged(r: Rect) { visible = Rect(r); kick() }
    override fun onStableAreaChanged(r: Rect) {}
    override fun onSurfaceDestroyed(c: SurfaceContainer) { surface = null; h.removeCallbacks(tick) }
    override fun onScroll(dx: Float, dy: Float) { scrollX += dx; scrollY += dy; kick() }
    override fun onFling(vx: Float, vy: Float) { scrollX -= vx / 6; scrollY -= vy / 6; kick() }

    override fun onClick(x: Float, y: Float) {
        h.post {
            if (power.contains(x, y)) { main.post { pc.toggle() }; return@post }
            if (tuner.contains(x, y)) { main.post { open("tuner") }; return@post }
            val era = Salon.era(); val sc = Sky.scene()
            val hit = HOTSPOTS.map { it.first }.filter { !(Store.b("visitor") && it == "photos") }.mapNotNull { k ->
                (Store.pos(era.id, k) ?: era.spot(k, sc))?.let { (px, py) -> k to hypot(offX + px / 100 * roomW - x, offY + py / 100 * roomH - y) }
            }.minByOrNull { it.second }?.takeIf { it.second < 48 * ui }?.first
            if (hit == null) focus = null
            else if (focus == hit) { focus = null; main.post { open(hit) } }
            else { focus = hit; focusAt = System.currentTimeMillis() }
            render()
        }
    }

    private fun decode(bytes: ByteArray, maxH: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1; while (o.outHeight / (s * 2) >= maxH) s *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun photo(f: File): Bitmap? = photos.getOrPut(f.name) { runCatching { decode(f.readBytes(), 300) }.getOrNull() }

    private val fill = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val txt = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private fun pillWidth(text: String): Float { txt.textSize = 18 * ui; txt.typeface = Wall.body; return txt.measureText(text) + 28 * ui }

    private fun pill(c: Canvas, x: Float, y: Float, text: String, maxW: Float) {
        val w = pillWidth(text).coerceAtMost(maxW); val hh = 40 * ui
        txt.color = 0xFFEADFCB.toInt()
        val r = RectF(x, y, x + w, y + hh)
        c.drawRoundRect(r, hh / 2, hh / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD917120E.toInt() })
        c.drawRoundRect(r, hh / 2, hh / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ui; color = 0x80C9A45C.toInt() })
        c.drawText(TextUtils.ellipsize(text, txt, w - 27 * ui, TextUtils.TruncateAt.END).toString(), x + 14 * ui, y + hh / 2 - (txt.ascent() + txt.descent()) / 2, txt)
    }

    private fun render() {
        val sc0 = surface ?: return
        val s = sc0.surface ?: return
        if (!s.isValid) return
        if (pc.playing != wasPlaying) { wasPlaying = pc.playing; main.post(onPlayingChanged) }
        if (focus != null && System.currentTimeMillis() - focusAt > 5000) focus = null
        val era = Salon.era(); val sc = Sky.scene()
        val key = era.id + sc + Store.s("myroom")
        val t = System.currentTimeMillis()
        // no internet yet when the car starts? try the picture again instead of staying dark
        if (key != roomKey || (room == null && t > roomRetryAt)) {
            if (key != roomKey) { scrollX = Float.NaN; scrollY = Float.NaN }
            room = runCatching { decode(Salon.bytes(era, sc), 1080) }.getOrNull(); roomKey = key; roomRetryAt = System.currentTimeMillis() + 8000
        }
        val c = runCatching { s.lockCanvas(null) }.getOrNull() ?: return
        try { draw(c, era, sc) } finally { runCatching { s.unlockCanvasAndPost(c) } }
    }

    private fun draw(c: Canvas, era: Era, sc: String) {
        val W = c.width.toFloat(); val H = c.height.toFloat()
        c.drawColor(0xFF17120E.toInt())
        // the part of the screen Android Auto leaves free of its own buttons
        val v = Rect(visible).takeIf { !it.isEmpty && it.intersect(0, 0, W.toInt(), H.toInt()) } ?: Rect(0, 0, W.toInt(), H.toInt())
        ui = dp * CarLayout.scale(v.width() / dp, v.height() / dp)
        val gap = 16 * ui; val bh = 76 * ui
        tuner = RectF(v.left + gap, v.bottom - gap - bh, v.right - gap, v.bottom - gap)
        room?.let { r ->
            val f = Store.pos(era.id, "radio") ?: era.spot("radio", sc) ?: (50f to 50f)
            val q = CarLayout.room(r.width.toFloat(), r.height.toFloat(), W, H, scrollX, scrollY, f.first, f.second, v.exactCenterX(), (v.top + tuner.top) / 2)
            scrollX = q.scrollX; scrollY = q.scrollY; offX = q.x; offY = q.y; roomW = q.w; roomH = q.h
            c.drawBitmap(r, null, RectF(offX, offY, offX + roomW, offY + roomH), fill)
            val px = era.px[sc] ?: era.px.values.firstOrNull() ?: (1f to 1f)
            fun sx(p: Float) = offX + p / px.first * roomW
            fun sy(p: Float) = offY + p / px.second * roomH
            // your pictures in the frames
            if (!Store.b("visitor")) era.frames[sc].orEmpty().forEachIndexed { i, q ->
                Store.framePhoto(era.id, i)?.let { photo(it) }?.let { b ->
                    val dst = RectF(sx(q.minOf { it.first }), sy(q.minOf { it.second }), sx(q.maxOf { it.first }), sy(q.maxOf { it.second }))
                    val k = max(dst.width() / b.width, dst.height() / b.height)
                    val cw = dst.width() / k; val ch = dst.height() / k
                    val src = Rect(((b.width - cw) / 2).toInt(), ((b.height - ch) / 2).toInt(), ((b.width + cw) / 2).toInt(), ((b.height + ch) / 2).toInt())
                    c.drawBitmap(b, src, dst, fill)
                }
            }
            // the real weather through the window
            era.glass[sc]?.let { g ->
                val rr = RectF(offX + g[0] / 100 * roomW, offY + g[1] / 100 * roomH, offX + g[2] / 100 * roomW, offY + g[3] / 100 * roomH)
                c.save(); c.clipRect(rr); c.translate(rr.left, rr.top)
                Wall.effects(c, rr.width().toInt().coerceAtLeast(1), rr.height().toInt().coerceAtLeast(1), Wall.scene(Sky.weather)); c.restore()
            }
            if (sc == "night" && !Store.b("lamp", true)) c.drawColor(Color.argb(115, 0, 0, 0))
            // the radio glows while it plays
            if (pc.playing) (Store.pos(era.id, "radio") ?: era.spot("radio", sc))?.let { (x, y) ->
                val cx = offX + x / 100 * roomW; val cy = offY + y / 100 * roomH
                c.drawCircle(cx, cy, 110 * ui, Paint().apply { shader = RadialGradient(cx, cy, 110 * ui, Color.argb(140, 217, 164, 65), Color.TRANSPARENT, Shader.TileMode.CLAMP) })
            }
            // the dots: tap once for the name, twice to open
            HOTSPOTS.filter { !(Store.b("visitor") && it.first == "photos") }.forEach { (k, label) ->
                (Store.pos(era.id, k) ?: era.spot(k, sc))?.let { (x, y) ->
                    val cx = offX + x / 100 * roomW; val cy = offY + y / 100 * roomH
                    if (cx < -20 || cx > W + 20 || cy < -20 || cy > H + 20) return@let
                    val on = focus == k
                    c.drawCircle(cx, cy, (if (on) 20 else 14) * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(cx, cy, (if (on) 20 else 14) * ui, Color.argb(if (on) 170 else 110, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP) })
                    c.drawCircle(cx, cy, 6 * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 255, 255, 255) })
                    if (on) {
                        val name = Store.s("lbl_$k")?.ifBlank { null } ?: cc.getString(label)
                        txt.textSize = 16 * ui; txt.typeface = Wall.body
                        val tw = txt.measureText(name) + 24 * ui
                        val lx = (cx - tw / 2).coerceIn(v.left.toFloat(), max(v.left.toFloat(), v.right - tw)) // the name stays on the screen
                        val r2 = RectF(lx, cy + 14 * ui, lx + tw, cy + 44 * ui)
                        c.drawRoundRect(r2, 15 * ui, 15 * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEBF2E8D5.toInt() })
                        txt.color = 0xFF231A12.toInt(); c.drawText(name, r2.left + 12 * ui, r2.centerY() - (txt.ascent() + txt.descent()) / 2, txt)
                    }
                }
            }
        }
        // widgets: clock & date, speed, weather. They wrap in a narrow split screen; what doesn't fit is left out
        val loc = Locale(currentLang()); val now = Date()
        val clock = SimpleDateFormat("HH:mm", loc).format(now)
        val pills = listOfNotNull(
            if (v.width() < 520 * dp) clock else clock + "  ·  " + SimpleDateFormat("EEE d MMM", loc).format(now),
            (carKmh ?: Speed.kmh)?.let { "$it km/h" },
            Sky.weather?.let { "${it.icon} ${it.temp}° ${it.place}" })
        val room4 = v.width() - 2 * gap
        CarLayout.flow(pills.map { pillWidth(it).coerceAtMost(room4) }, v.left + gap, v.top + gap, v.right - gap, tuner.top - 8 * ui, 40 * ui, 8 * ui)
            .forEachIndexed { i, at -> at?.let { pill(c, it.first, it.second, pills[i], room4) } }
        // the wooden tuner
        c.drawRoundRect(tuner, 26 * ui, 26 * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(tuner.left, 0f, tuner.right, 0f, intArrayOf(0xFF3A2A1C.toInt(), 0xFF5A4028.toInt(), 0xFF3E2C1D.toInt(), 0xFF56402A.toInt()), null, Shader.TileMode.CLAMP) })
        val pr = bh / 2 - 8 * ui
        power = RectF(tuner.right - 10 * ui - 2 * pr, tuner.centerY() - pr, tuner.right - 10 * ui, tuner.centerY() + pr)
        val pill = RectF(tuner.left + 10 * ui, tuner.top + 9 * ui, power.left - 12 * ui, tuner.bottom - 9 * ui)
        c.drawRoundRect(pill, 14 * ui, 14 * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, pill.top, 0f, pill.bottom, 0xFFF6EBCF.toInt(), 0xFFE6CF93.toInt(), Shader.TileMode.CLAMP) })
        c.drawCircle(pill.left + 18 * ui, pill.centerY(), 6 * ui, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (pc.playing) 0xFFC2452F.toInt() else 0xFF8C7F6A.toInt() })
        val tx = pill.left + 34 * ui; val avail = pill.right - tx - 12 * ui
        txt.color = 0xFF231A12.toInt(); txt.typeface = Wall.display; txt.textSize = 24 * ui
        val title = pc.name.ifBlank { cc.getString(R.string.app_name) }
        val sub = pc.sub
        c.drawText(TextUtils.ellipsize(title, txt, avail, TextUtils.TruncateAt.END).toString(), tx, if (sub.isBlank()) pill.centerY() + 8 * ui else pill.centerY() - 2 * ui, txt)
        if (sub.isNotBlank()) {
            txt.typeface = Wall.body; txt.textSize = 14 * ui; txt.color = 0xA6231A12.toInt()
            c.drawText(TextUtils.ellipsize(sub, txt, avail, TextUtils.TruncateAt.END).toString(), tx, pill.centerY() + 18 * ui, txt)
        }
        c.drawCircle(power.centerX(), power.centerY(), pr, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(power.centerX() - pr / 3, power.centerY() - pr / 3, pr * 1.4f, intArrayOf(0xFFF3DC9C.toInt(), 0xFFC9A45C.toInt(), 0xFF8C6A2E.toInt()), null, Shader.TileMode.CLAMP) })
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF231A12.toInt(); style = Paint.Style.STROKE; strokeWidth = 3 * ui; strokeCap = Paint.Cap.ROUND }
        val ir = pr * .42f
        c.drawArc(RectF(power.centerX() - ir, power.centerY() - ir, power.centerX() + ir, power.centerY() + ir), -60f, 300f, false, ink)
        c.drawLine(power.centerX(), power.centerY() - ir * 1.25f, power.centerX(), power.centerY() - ir * .2f, ink)
    }
}
