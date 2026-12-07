/*
 * HTMOD Android : onglet CARTE : stations APRS, radiosondes et balises SARSAT sur OpenStreetMap
 * (nuit / topo), compteurs, fiche de l'epingle touchee (ouverture dans une appli de cartes).
 * Calque SAT : position des satellites du catalogue (au-dessus de l'horizon : nom et empreinte),
 * trace au sol du satellite choisi, observateur ; un satellite touche ouvre sa fiche resumee.
 * Position du telephone (point bleu, cercle de precision) : carte centree dessus a l'ouverture, touche ◎.
 * Station APRS touchee : trace de son chemin jusqu'a moi (par les relais dont la position est connue),
 * distance, direction et longueur du parcours dans la fiche.
 */
package com.htmod

import android.content.Intent
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PHONE_BLUE = 0xFF3F8CFF.toInt()

class MapScreen(act: MainActivity) : Screen(act) {
    override val title = tr("CARTE")
    private var map: MapView? = null
    private val frame = FrameLayout(act)
    private val counters = k.text(" ", 12f, Col.TEXT2, mono = true)
    private val info = k.card()
    private val infoTitle = k.text("", 20f, Col.TEXT, bold = true)
    private val infoSub = k.text("", 12f, Col.MUTED, mono = true)
    private val infoText = k.text("", 13f, Col.TEXT2, mono = true)
    private var marker: MapStore.Marker? = null
    private var sat: SatCatalog.Sat? = null
    private var mapVersion = -1L
    private var satDrawn = 0L
    private val night = k.key(tr("NUIT"), small = true) { map?.let { it.night = !it.night } }
    private val topo = k.key("TOPO", small = true) { map?.let { it.topo = !it.topo } }
    private var showSats = Prefs.getBoolean("map.sats", true)
    private val satKey = k.key("SAT", small = true) {
        showSats = !showSats
        Prefs.putBoolean("map.sats", showSats)
        if (!showSats && sat != null) show(null)
        map?.invalidate()
    }
    private var showCoverage = Prefs.getBoolean("map.coverage", false)
    private val covKey = k.key(tr("COUV"), small = true) {
        showCoverage = !showCoverage
        Prefs.putBoolean("map.coverage", showCoverage)
        map?.invalidate()
    }
    private val openKey = k.key(tr("OUVRIR DANS UNE APPLI DE CARTES"), small = true) { if (sat != null) openSat() else openMaps() }
    private val meKeys = k.hbox()
    /** Centrage sur le telephone attendu (premiere position apres l'ouverture de la carte). */
    private var pendingCenter = true
    private var gpsVersion = -1L
    private val phoneP = Paint(Paint.ANTI_ALIAS_FLAG)

    override val view: View = frame

    override fun onShow() {
        val e = engine ?: return
        if (map == null) {
            val m = MapView(act, "map", e.map)
            m.onTap = { show(it) }
            m.overlay = { g, mv -> if (showCoverage) drawCoverage(g, mv); if (showSats) drawSats(g, mv); drawRoute(g, mv); drawPhone(g, mv) }
            m.onTapPoint = { x, y -> tapSat(x, y) }
            map = m
            frame.addView(m, FrameLayout.LayoutParams(MATCH, MATCH))
            val keys = k.hbox().apply { setPadding(k.dp(10), k.dp(10), k.dp(10), 0) }
            keys.addView(night)
            keys.addView(topo, lp(WRAP, WRAP).apply { leftMargin = k.dp(6) })
            keys.addView(satKey, lp(WRAP, WRAP).apply { leftMargin = k.dp(6) })
            keys.addView(k.key(tr("TOUT"), small = true) { m.fitAll() }, lp(WRAP, WRAP).apply { leftMargin = k.dp(6) })
            keys.addView(covKey, lp(WRAP, WRAP).apply { leftMargin = k.dp(6) })
            keys.addView(View(act), lp(0, 1, 1f))
            keys.addView(k.key("−", small = true) { m.zoomOut() }, lp(k.dp(46), WRAP))
            keys.addView(k.key("+", small = true) { m.zoomIn() }, lp(k.dp(46), WRAP).apply { leftMargin = k.dp(6) })
            frame.addView(keys, FrameLayout.LayoutParams(MATCH, WRAP).gravity(Gravity.TOP))
            counters.background = round(Col.alpha(Col.BG, 0xD0), k.dp(10).toFloat())
            counters.setPadding(k.dp(10), k.dp(5), k.dp(10), k.dp(5))
            frame.addView(counters, FrameLayout.LayoutParams(WRAP, WRAP).gravity(Gravity.TOP or Gravity.START).apply {
                topMargin = k.dp(64); leftMargin = k.dp(10)
            })
            info.addView(infoTitle)
            info.addView(infoSub)
            info.addView(infoText, lp().apply { topMargin = k.dp(6) })
            val ik = k.hbox()
            ik.addView(openKey, lp(0, WRAP, 1f))
            ik.addView(k.key(tr("FERMER"), small = true) { show(null) }, lp(WRAP, WRAP).apply { leftMargin = k.dp(6) })
            info.addView(ik, lp().apply { topMargin = k.dp(10) })
            info.visibility = View.GONE
            frame.addView(info, FrameLayout.LayoutParams(MATCH, WRAP).gravity(Gravity.BOTTOM).apply { setMargins(k.dp(10), 0, k.dp(10), k.dp(26)) })
            meKeys.addView(k.key("◎", primary = true, small = true) { centerOnPhone(true) }, lp(k.dp(52), WRAP))
            frame.addView(meKeys, FrameLayout.LayoutParams(WRAP, WRAP).gravity(Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, k.dp(10), k.dp(26)) })
            // ouverture de la carte : centree sur le telephone (des la premiere position si elle n'est pas encore connue)
            if (PhoneGps.allowed(act)) centerOnPhone(false)
        }
    }

    /** Centre la carte sur la position du telephone (touche ◎ : demande l'autorisation ou explique si besoin). */
    private fun centerOnPhone(user: Boolean) {
        val m = map ?: return
        val f = PhoneGps.fix
        if (f == null || (!user && !PhoneGps.fresh())) {
            pendingCenter = true
            m.userMoved = false
            if (user) {
                if (!PhoneGps.allowed(act)) act.askLocation()
                else k.toast(if (PhoneGps.enabled(act)) tr("Recherche de la position du téléphone…") else tr("La localisation du téléphone est désactivée"))
            }
            if (f == null) return
        } else pendingCenter = false
        m.center(f.lat, f.lon, 13.0)
    }

    /** Point bleu du telephone et cercle de precision (gris si la position a plus de 10 min). */
    private fun drawPhone(g: Canvas, mv: MapView) {
        val f = PhoneGps.fix ?: return
        val c = mv.toScreen(f.lat, f.lon)
        val r = act.dp(7).toFloat()
        val acc = (f.accuracyM / 1000.0 / mv.kmPerPixel()).toFloat()
        val blue = if (PhoneGps.fresh()) PHONE_BLUE else Col.MUTED
        if (acc > r * 1.5f && acc < 4000f) {
            phoneP.style = Paint.Style.FILL; phoneP.color = Col.alpha(blue, 0x28)
            g.drawCircle(c.x, c.y, acc, phoneP)
            phoneP.style = Paint.Style.STROKE; phoneP.strokeWidth = act.dp(1).toFloat(); phoneP.color = Col.alpha(blue, 0x80)
            g.drawCircle(c.x, c.y, acc, phoneP)
        }
        phoneP.style = Paint.Style.FILL
        phoneP.color = 0xFFFFFFFF.toInt()
        g.drawCircle(c.x, c.y, r + act.dp(2.5f), phoneP)
        phoneP.color = blue
        g.drawCircle(c.x, c.y, r, phoneP)
    }


    // ------------------------------------------------------------------ Chemin station APRS -> moi

    private val routeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val routeDot = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Ma position : GPS du telephone, sinon GPS du poste, sinon position d'observation. */
    private fun myPos(): DoubleArray? {
        PhoneGps.fix?.let { return doubleArrayOf(it.lat, it.lon) }
        val r = engine?.radio
        if (r != null && r.gpsLocked() && !r.gpsLat().isNaN()) return doubleArrayOf(r.gpsLat(), r.gpsLon())
        val lat = Prefs.get("obsLat", "").toDoubleOrNull()
        val lon = Prefs.get("obsLon", "").toDoubleOrNull()
        return if (lat != null && lon != null && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) doubleArrayOf(lat, lon) else null
    }

    /** Relais de la derniere trame et points station, relais (null = position inconnue), moi ; null si pas APRS. */
    private fun route(m: MapStore.Marker): Pair<List<String>, List<DoubleArray?>>? {
        if (m.kind != MapStore.KIND_APRS) return null
        val me = myPos() ?: return null
        val reps = Aprs.repeaters(Aprs.tnc2In(m.details))
        val pts = ArrayList<DoubleArray?>()
        pts.add(doubleArrayOf(m.lat, m.lon))
        val store = engine?.map
        for (c in reps) pts.add(store?.get("A:" + c)?.let { doubleArrayOf(it.lat, it.lon) })
        pts.add(me)
        return Pair(reps, pts)
    }

    /** Trait ambre station -> relais connus -> moi, relais marques et nommes. */
    private fun drawRoute(g: Canvas, mv: MapView) {
        val m = marker ?: return
        if (info.visibility != View.VISIBLE) return
        val (reps, pts) = route(m) ?: return
        val path = Path()
        var first = true
        for (p in pts) {
            if (p == null) continue
            val c = mv.toScreen(p[0], p[1])
            if (first) path.moveTo(c.x, c.y) else path.lineTo(c.x, c.y)
            first = false
        }
        routeP.pathEffect = null
        routeP.strokeWidth = act.dp(6).toFloat(); routeP.color = Col.alpha(Col.BG, 0x90)
        g.drawPath(path, routeP)
        routeP.strokeWidth = act.dp(3).toFloat(); routeP.color = Col.AMBER
        routeP.pathEffect = DashPathEffect(floatArrayOf(act.dp(10).toFloat(), act.dp(6).toFloat()), 0f)
        g.drawPath(path, routeP)
        for (i in reps.indices) {
            val p = pts[i + 1] ?: continue
            val c = mv.toScreen(p[0], p[1])
            routeDot.color = Col.BG
            g.drawCircle(c.x, c.y, act.dp(7).toFloat(), routeDot)
            routeDot.color = Col.AMBER
            g.drawCircle(c.x, c.y, act.dp(5).toFloat(), routeDot)
            val t = (i + 1).toString() + " " + reps[i]
            val w = satLbl.measureText(t)
            val bx = c.x + act.dp(9)
            g.drawRoundRect(RectF(bx - act.dp(4), c.y - act.dp(10), bx + w + act.dp(4), c.y + act.dp(6)), act.dp(5).toFloat(), act.dp(5).toFloat(), satBox)
            g.drawText(t, bx, c.y + act.dp(2), satLbl)
        }
    }

    /** Centre la carte sur une epingle (depuis APRS ou les decodages) et ouvre sa fiche. */
    fun focus(key: String) {
        onShow()
        val m = engine?.map?.get(key) ?: return
        pendingCenter = false
        map?.center(m.lat, m.lon, 11.0)
        show(m)
    }

    private fun show(m: MapStore.Marker?) {
        marker = m
        sat = null
        if (m == null) { info.visibility = View.GONE; meKeys.visibility = View.VISIBLE; return }
        meKeys.visibility = View.GONE
        infoTitle.text = m.title
        infoTitle.setTextColor(MapView.kindColor(m.kind))
        infoSub.text = m.subtitle + "  ·  " + SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(m.time))
        val rt = route(m)
        infoText.text = if (rt == null) m.details else Aprs.routeText(rt.first, rt.second) + "\n" + m.details
        openKey.setLabel(tr("OUVRIR DANS UNE APPLI DE CARTES"))
        info.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ Calque couverture APRS

    private val covFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val covLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val covDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val covLbl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = act.dp(11).toFloat(); typeface = MONO; color = Col.TEXT2 }
    private val covSpan = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = act.dp(11).toFloat(); typeface = BOLD; color = Col.AMBER }

    /** Relie les stations APRS les plus eloignees (enveloppe convexe) et affiche la portee maximale. */
    private fun drawCoverage(g: Canvas, mv: MapView) {
        val e = engine ?: return
        val pts = e.map.all().filter { it.kind == MapStore.KIND_APRS }.map { doubleArrayOf(it.lat, it.lon) }
        if (pts.size < 2) { covLegend(g, mv, pts.size, 0.0, 0.0); return }
        val sp = pts.map { mv.toScreen(it[0], it[1]) }
        val hull = hullIndices(sp)
        val path = Path()
        for ((i, idx) in hull.withIndex()) {
            val c = sp[idx]
            if (i == 0) path.moveTo(c.x, c.y) else path.lineTo(c.x, c.y)
        }
        if (hull.size >= 3) path.close()
        val line = if (mv.night) 0xFF5ADCFF.toInt() else 0xFF0082BE.toInt()
        if (hull.size >= 3) { covFill.color = Col.alpha(line, 0x2D); g.drawPath(path, covFill) }
        covLine.color = Col.alpha(line, 0xE6)
        covLine.strokeWidth = act.dp(2).toFloat()
        covLine.pathEffect = DashPathEffect(floatArrayOf(act.dp(10).toFloat(), act.dp(6).toFloat()), 0f)
        g.drawPath(path, covLine)
        covLine.pathEffect = null
        for (idx in hull) {
            val c = sp[idx]
            covDot.color = Col.BG; g.drawCircle(c.x, c.y, act.dp(5).toFloat(), covDot)
            covDot.color = line; g.drawCircle(c.x, c.y, act.dp(3).toFloat(), covDot)
        }
        var maxKm = 0.0; var a = -1; var b = -1
        for (i in hull.indices) for (j in i + 1 until hull.size) {
            val pi = pts[hull[i]]; val pj = pts[hull[j]]
            val d = km(pi[0], pi[1], pj[0], pj[1])
            if (d > maxKm) { maxKm = d; a = hull[i]; b = hull[j] }
        }
        if (a >= 0) {
            val ca = sp[a]; val cb = sp[b]
            covLine.color = Col.alpha(Col.BG, 0x96); covLine.strokeWidth = act.dp(5).toFloat()
            g.drawLine(ca.x, ca.y, cb.x, cb.y, covLine)
            covLine.color = Col.AMBER; covLine.strokeWidth = act.dp(2.5f).toFloat()
            g.drawLine(ca.x, ca.y, cb.x, cb.y, covLine)
            val t = String.format(Locale.ROOT, "%.0f km", maxKm)
            val mx = (ca.x + cb.x) / 2; val my = (ca.y + cb.y) / 2
            val tw = covSpan.measureText(t)
            g.drawRoundRect(RectF(mx - tw / 2 - act.dp(5), my - act.dp(10), mx + tw / 2 + act.dp(5), my + act.dp(6)), act.dp(5).toFloat(), act.dp(5).toFloat(), satBox)
            g.drawText(t, mx - tw / 2, my + act.dp(3), covSpan)
        }
        covLegend(g, mv, pts.size, maxKm, areaKm2(pts, hull))
    }

    private fun covLegend(g: Canvas, mv: MapView, n: Int, maxKm: Double, area: Double) {
        val s = if (n < 2) tr("COUVERTURE APRS · 2 stations minimum")
            else String.format(Locale.ROOT, tr("COUVERTURE · %d stations · max %.0f km · ~%s km²"), n, maxKm, group(area))
        val tw = covLbl.measureText(s)
        val x = (mv.width - tw) / 2f
        val y = mv.height - act.dp(46).toFloat()
        g.drawRoundRect(RectF(x - act.dp(10), y, x + tw + act.dp(10), y + act.dp(22)), act.dp(10).toFloat(), act.dp(10).toFloat(), satBox)
        g.drawText(s, x, y + act.dp(15), covLbl)
    }

    /** Surface de l'enveloppe en km2 (projection equirectangulaire autour de la latitude moyenne). */
    private fun areaKm2(pts: List<DoubleArray>, hull: IntArray): Double {
        if (hull.size < 3) return 0.0
        var lat0 = 0.0
        for (idx in hull) lat0 += pts[idx][0]
        lat0 /= hull.size
        val kx = 111.320 * Math.cos(Math.toRadians(lat0)); val ky = 110.574
        var area = 0.0
        for (i in hull.indices) {
            val p1 = pts[hull[i]]; val p2 = pts[hull[(i + 1) % hull.size]]
            area += (p1[1] * kx) * (p2[0] * ky) - (p2[1] * kx) * (p1[0] * ky)
        }
        return Math.abs(area) / 2
    }

    private fun group(v: Double): String {
        val s = Math.round(v).toString()
        val b = StringBuilder()
        for (i in s.indices) { if (i > 0 && (s.length - i) % 3 == 0) b.append(' '); b.append(s[i]) }
        return b.toString()
    }

    /** Distance orthodromique (km). */
    private fun km(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val R = 6371.0088
        val dla = Math.toRadians(la2 - la1); val dlo = Math.toRadians(lo2 - lo1)
        val s = Math.sin(dla / 2) * Math.sin(dla / 2) +
            Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dlo / 2) * Math.sin(dlo / 2)
        return 2 * R * Math.asin(Math.min(1.0, Math.sqrt(s)))
    }

    /** Enveloppe convexe (chaine monotone d'Andrew) ; indices dans l'ordre du contour. */
    private fun hullIndices(p: List<android.graphics.PointF>): IntArray {
        val n = p.size
        val idx = (0 until n).sortedWith(compareBy({ p[it].x }, { p[it].y }))
        val h = IntArray(2 * n)
        var k = 0
        for (ii in 0 until n) {
            val i = idx[ii]
            while (k >= 2 && cross(p[h[k - 2]], p[h[k - 1]], p[i]) <= 0) k--
            h[k++] = i
        }
        val lower = k + 1
        for (ii in n - 2 downTo 0) {
            val i = idx[ii]
            while (k >= lower && cross(p[h[k - 2]], p[h[k - 1]], p[i]) <= 0) k--
            h[k++] = i
        }
        return h.copyOf(Math.max(1, k - 1))
    }

    private fun cross(o: android.graphics.PointF, a: android.graphics.PointF, b: android.graphics.PointF) =
        (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    // ------------------------------------------------------------------ Calque satellites

    private val satDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val satLbl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = act.dp(11).toFloat(); typeface = BOLD; color = Col.AMBER }
    private val satBox = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Col.alpha(Col.BG, 0xD0) }
    private val footP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = act.dp(1.2f).toFloat() }
    private val trackP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = act.dp(2).toFloat(); color = Col.AMBER }

    /**
     * Satellites sous l'horizon : petit point discret ; au-dessus de l'horizon de l'observateur : point
     * ambre, nom et empreinte (zone ou il est recevable) ; satellite choisi : trace au sol (passe en
     * pointilles, a venir en trait plein) et empreinte marquee.
     */
    private fun drawSats(g: Canvas, mv: MapView) {
        val sm = engine?.sats ?: return
        satDrawn = System.currentTimeMillis()
        val chosen = sat ?: sm.selected
        if (chosen != null) {
            val tr0 = if (chosen === sm.selected) sm.track else emptyList()
            if (tr0.size > 1) {
                val nowIdx = Math.min(tr0.size - 1, ((System.currentTimeMillis() - (sm.trackAt - 50 * 60_000L)) / 30_000L).toInt()).coerceAtLeast(0)
                for ((part, dashed) in listOf(tr0.subList(0, nowIdx + 1) to true, tr0.subList(nowIdx, tr0.size) to false)) {
                    val p = Path()
                    var prevX = Float.NaN
                    for ((i, pt) in part.withIndex()) {
                        val sp = mv.toScreen(pt[0], pt[1])
                        if (i == 0 || Math.abs(sp.x - prevX) > mv.width / 2f) p.moveTo(sp.x, sp.y) else p.lineTo(sp.x, sp.y)
                        prevX = sp.x
                    }
                    trackP.pathEffect = if (dashed) DashPathEffect(floatArrayOf(10f, 10f), 0f) else null
                    g.drawPath(p, trackP)
                }
            }
        }
        val small = act.dp(2.5f).toFloat()
        val big = act.dp(5).toFloat()
        val w = mv.width
        val h = mv.height
        val above = ArrayList<Pair<SatCatalog.Sat, SatTrack.Look>>()
        for (s in sm.catalog.all()) {
            val l = sm.looks[s.norad] ?: continue
            if (l.elDeg > 0 || s === chosen) { above.add(s to l); continue }
            val c = mv.toScreen(l.latDeg, l.lonDeg)
            if (c.x < -10 || c.y < -10 || c.x > w + 10 || c.y > h + 10) continue
            satDot.color = Col.alpha(Col.AMBER, 0x70)
            g.drawCircle(c.x, c.y, small, satDot)
        }
        // dessines en dernier (au-dessus des points discrets) ; noms par elevation decroissante, un nom qui
        // chevaucherait un nom deja place est omis (le point reste) ; empreinte du seul satellite choisi
        above.sortWith(compareBy<Pair<SatCatalog.Sat, SatTrack.Look>> { it.first !== chosen }.thenByDescending { it.second.elDeg })
        val placed = ArrayList<RectF>()
        for ((s, l) in above) {
            val c = mv.toScreen(l.latDeg, l.lonDeg)
            if (s === chosen) {
                val rpx = (l.footprintKm / mv.kmPerPixel()).toFloat()
                footP.color = Col.alpha(Col.AMBER, 0xC0)
                if (rpx in 2f..5000f) g.drawCircle(c.x, c.y, rpx, footP)
            }
            if (c.x < -60 || c.y < -60 || c.x > w + 60 || c.y > h + 60) continue
            satDot.color = Col.alpha(Col.BG, 0xE0)
            g.drawCircle(c.x, c.y, big + 3, satDot)
            satDot.color = if (l.elDeg > 0) Col.AMBER else Col.alpha(Col.AMBER, 0xA0)
            g.drawCircle(c.x, c.y, big, satDot)
            val label = s.name + if (l.elDeg > 0) String.format(Locale.ROOT, " %.0f°", l.elDeg) else ""
            val tw = satLbl.measureText(label)
            val box = RectF(c.x + big + 4, c.y - satLbl.textSize, c.x + big + 12 + tw, c.y + satLbl.textSize * 0.45f)
            if (placed.any { RectF.intersects(it, box) }) continue
            placed.add(box)
            g.drawRoundRect(box, 8f, 8f, satBox)
            g.drawText(label, c.x + big + 8, c.y + satLbl.textSize * 0.15f, satLbl)
        }
        // observateur : confondu avec le point bleu quand il suit le telephone
        sm.observer?.takeIf { o -> PhoneGps.fix.let { f -> f == null || PhoneGps.km(o.latDeg, o.lonDeg, f.lat, f.lon) > 0.3 } }?.let {
            val o = mv.toScreen(it.latDeg, it.lonDeg)
            satDot.color = Col.alpha(Col.BG, 0xE0)
            g.drawCircle(o.x, o.y, act.dp(6).toFloat() + 2, satDot)
            satDot.color = Col.CYAN
            g.drawCircle(o.x, o.y, act.dp(6).toFloat(), satDot)
        }
    }

    /** Appui hors epingle : satellite le plus proche (au-dessus de l'horizon en priorite). */
    private fun tapSat(x: Float, y: Float): Boolean {
        if (!showSats) return false
        val sm = engine?.sats ?: return false
        val mv = map ?: return false
        var best: SatCatalog.Sat? = null
        var bd = Double.MAX_VALUE
        for (s in sm.catalog.all()) {
            val l = sm.looks[s.norad] ?: continue
            val p = mv.toScreen(l.latDeg, l.lonDeg)
            val d = Math.hypot((p.x - x).toDouble(), (p.y - y).toDouble()) - (if (l.elDeg > 0) act.dp(8) else 0)
            if (d < bd) { bd = d; best = s }
        }
        if (best == null || bd > act.dp(22)) return false
        showSat(best)
        return true
    }

    private fun showSat(s: SatCatalog.Sat) {
        val sm = engine?.sats ?: return
        marker = null
        sat = s
        sm.select(s) // trace au sol et passages calcules par le module satellites
        infoTitle.setTextColor(Col.AMBER)
        infoTitle.text = s.name
        openKey.setLabel(tr("FICHE DU SATELLITE"))
        meKeys.visibility = View.GONE
        updateSatInfo()
        info.visibility = View.VISIBLE
        map?.invalidate()
    }

    private fun updateSatInfo() {
        val s = sat ?: return
        val sm = engine?.sats ?: return
        val l = sm.looks[s.norad]
        infoSub.text = "NORAD " + s.norad + if (sm.catalog.isSstv(s)) "  ·  SSTV" else ""
        infoText.text = if (l == null) tr("Position incalculable (TLE trop ancien ?)") else
            String.format(Locale.ROOT, "%.2f, %.2f  ·  %.0f km\n", l.latDeg, l.lonDeg, l.altKm) +
                (if (l.elDeg > 0) String.format(Locale.ROOT, tr("Visible : élévation %.0f°, azimut %.0f°, distance %.0f km"), l.elDeg, l.azDeg, l.rangeKm)
                 else tr("Sous l'horizon") + sm.next(s).let { if (it.isEmpty()) "" else tr(" · prochain passage ") + it })
    }

    private fun openSat() {
        val s = sat ?: return
        act.showSat(s)
    }

    private fun openMaps() {
        val m = marker ?: return
        val geo = String.format(Locale.ROOT, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", m.lat, m.lon, m.lat, m.lon, Uri.encode(m.title))
        try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geo))) }
        catch (e: Exception) {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.ROOT, "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=13/%.6f/%.6f", m.lat, m.lon, m.lat, m.lon))))
        }
    }

    override fun refresh() {
        val e = engine ?: return
        val m = map ?: return
        night.setSel(m.night)
        topo.setSel(m.topo)
        satKey.setSel(showSats)
        covKey.setSel(showCoverage)
        if (showSats && System.currentTimeMillis() - satDrawn > 2000) { // positions recalculees toutes les 2 s
            satDrawn = System.currentTimeMillis()
            m.invalidate()
            updateSatInfo()
        }
        if (PhoneGps.version != gpsVersion) {
            gpsVersion = PhoneGps.version
            if (pendingCenter && !m.userMoved && PhoneGps.fix != null && m.width > 0) centerOnPhone(false)
            marker?.let { mk -> if (info.visibility == View.VISIBLE) show(mk) } // distance jusqu'a moi
            m.invalidate()
        }
        counters.text = "APRS " + e.map.count(MapStore.KIND_APRS) + "  ·  " + tr("SONDES ") + e.map.count(MapStore.KIND_SONDE) +
            "  ·  SARSAT " + e.map.count(MapStore.KIND_SARSAT) +
            if (showSats) "  ·  SAT " + e.sats.looks.values.count { it.elDeg > 0 } else ""
        if (e.map.version != mapVersion) {
            mapVersion = e.map.version
            m.invalidate()
            marker?.let { mk -> e.map.get(mk.key)?.let { if (info.visibility == View.VISIBLE) show(it) } }
        }
    }
}
