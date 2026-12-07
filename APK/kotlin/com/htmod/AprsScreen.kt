/*
 * HTMOD Android : onglet APRS : trafic recu (TNC du poste + demodulateur logiciel), fiche de la trame
 * (voir sur la carte) ; emission par le TNC du poste (balise de position, statut, message, balise auto) ;
 * reglages APRS du poste modifiables (indicatif, SSID, symbole, commentaire, chemin, balise, PTT...).
 */
package com.htmod

import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AprsScreen(act: MainActivity) : Screen(act) {
    override val title = "APRS"
    private var rows: List<Engine.AprsRow> = emptyList()
    private val tf = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val header = k.text(" ", 12.5f, Col.MUTED, mono = true)
    private val empty = k.text(tr("Aucune trame APRS reçue pour l'instant."), 14f, Col.MUTED).apply { setPadding(k.dp(16), k.dp(16), k.dp(16), k.dp(16)) }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val v = (convert as? LinearLayout) ?: k.vbox().apply {
                setPadding(k.dp(14), k.dp(10), k.dp(14), k.dp(10))
                val top = k.hbox()
                top.addView(k.text("", 12.5f, Col.MUTED, mono = true), lp(k.dp(74), WRAP))
                top.addView(k.text("", 16f, Col.CYAN, bold = true), lp(0, WRAP, 1f))
                top.addView(k.text("", 12f, Col.TEXT2, mono = true))
                addView(top)
                addView(k.text("", 13.5f, Col.TEXT2), lp().apply { leftMargin = k.dp(74) })
            }
            val r = rows[p]
            val top = v.getChildAt(0) as LinearLayout
            (top.getChildAt(0) as TextView).text = tf.format(Date(r.time))
            (top.getChildAt(1) as TextView).text = r.name + if (r.via.isEmpty()) "" else "  (" + r.via + ")"
            (top.getChildAt(2) as TextView).text = r.type + if (r.origin == "TNC") "" else " ·"
            (v.getChildAt(1) as TextView).text = listOf(r.pos, r.info.ifEmpty { r.tnc2 }).filter { it.isNotEmpty() }.joinToString("\n")
            v.setBackgroundColor(if (p % 2 == 0) Col.CARD else Col.alpha(Col.CARD, 0x80))
            return v
        }
    }

    private val list = ListView(act).apply {
        adapter = this@AprsScreen.adapter
        divider = null
        setSelector(android.R.color.transparent)
        setOnItemClickListener { _, _, p, _ -> detail(rows[p]) }
    }

    // emission
    private val params = k.vbox()
    private val infoField = k.field(Prefs.get("aprsTxInfo", ""), tr("vide = balise de position"))
    private val txStatus = k.text(" ", 12.5f, Col.MUTED, mono = true)
    private val sendKey = k.key(tr("ÉMETTRE TRAME"), primary = true) { send() }
    private val autoSw = k.switchRow(tr("Balise automatique (intervalle du poste)"), false) { on -> auto(on) }
    private var paramsText = ""

    private val traffic = k.vbox(k.dp(12)).apply {
        addView(header, lp().apply { bottomMargin = k.dp(8) })
        val box = k.card().apply { setPadding(0, k.dp(6), 0, k.dp(6)) }
        box.addView(empty)
        box.addView(list, lp(MATCH, 0, 1f))
        addView(box, lp(MATCH, 0, 1f))
    }

    private val tx = k.scroll(k.vbox(k.dp(12)).apply {
        addView(k.card().apply {
            addView(k.label(tr("Réglages APRS du poste")), lp().apply { bottomMargin = k.dp(8) })
            addView(params)
            addView(k.key(tr("RELIRE LE POSTE"), small = true) { k.err(engine?.aprsTx?.reload()) }, lp(WRAP, WRAP).apply { topMargin = k.dp(10) })
        })
        addView(k.card().apply {
            addView(k.label(tr("Champ d'information")), lp().apply { bottomMargin = k.dp(6) })
            addView(infoField)
            addView(k.note(tr("Ex. « >En écoute » (statut) ou « :F4ABC    :Bonjour » (message) ; vide = position + commentaire du poste.")))
            addView(autoSw, lp().apply { topMargin = k.dp(8) })
            addView(txStatus, lp().apply { topMargin = k.dp(6); bottomMargin = k.dp(10) })
            addView(sendKey)
            addView(k.note(tr("La trame est modulée par le TNC du poste et émise dès que le canal est libre, sur le canal nommé « APRS » s'il existe, sinon sur celui du VFO A. Réservé aux radioamateurs.")))
        })
    })

    // reglages APRS du poste (modifiables) et de HTMod
    private var dirty = false
    private var filling = false
    private var shownSet: Radio.AprsSettings? = null
    private var shownPath: String? = null
    private var savedFrom: Radio.AprsSettings? = null
    private var resultUntil = 0L
    private val caps = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val num = InputType.TYPE_CLASS_NUMBER
    private val symName = k.text(" ", 13.5f, Col.TEXT2)
    private val fCall = edit("F4ABC", caps, 6)
    private val fSsid = edit("0–15", num, 2)
    private val fSym = edit("/[", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 2) { showSymName() }
    private val fComment = edit(tr("18 caractères max."), InputType.TYPE_CLASS_TEXT, 18, mono = false)
    private val fPath = edit(AprsTxMod.DEFAULT_PATH, caps, 40)
    private val fInterval = edit(tr("secondes"), num, 4)
    private val fmt = k.choice(listOf("BSS", "APRS"), 1) { if (!filling) dirty = true }
    private val swShare = sw(tr("Balise de position du poste (partage de position)"))
    private val swSmart = sw(tr("SmartBeacon (intervalle selon la vitesse)"))
    private val swPttPos = sw(tr("Envoyer la position au relâchement du PTT"))
    private val swPttId = sw(tr("Envoyer le texte d'identification au relâchement du PTT"))
    private val fPttId = edit(tr("12 caractères max."), InputType.TYPE_CLASS_TEXT, 12, mono = false)
    private val swVolt = sw(tr("Joindre la tension de la batterie"))
    private val swCheck = sw(tr("Autoriser la demande de position à distance"))
    private val fFwd = edit("0–15", num, 2)
    private val fTtl = edit("0–15", num, 2)
    private val swSoft = k.switchRow(tr("APRS : démodulateur logiciel en plus du TNC du poste"), Prefs.getBoolean("swAprs", true)) { Prefs.putBoolean("swAprs", it) }
    private val setStatus = k.text(" ", 12.5f, Col.MUTED, mono = true)

    private fun edit(hint: String, type: Int, max: Int, mono: Boolean = true, onChange: (() -> Unit)? = null): EditText =
        k.field("", hint, type, mono).apply {
            filters = arrayOf(InputFilter.LengthFilter(max))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { if (!filling) dirty = true; onChange?.invoke() }
            })
        }

    private fun sw(label: String) = k.switchRow(label, false) { if (!filling) dirty = true }

    private fun row(vararg items: Pair<String, View>): LinearLayout = k.hbox(Gravity.TOP).apply {
        items.forEachIndexed { i, (t, v) ->
            val col = k.vbox()
            col.addView(k.text(t, 12.5f, Col.MUTED), lp().apply { bottomMargin = k.dp(4) })
            col.addView(v)
            addView(col, lp(0, WRAP, 1f).apply { if (i > 0) leftMargin = k.dp(8) })
        }
    }

    private val settings = k.scroll(k.vbox(k.dp(12)).apply {
        addView(k.card().apply {
            addView(k.label(tr("Station")), lp().apply { bottomMargin = k.dp(8) })
            addView(row(Pair(tr("Indicatif"), fCall), Pair("SSID", fSsid)), lp().apply { bottomMargin = k.dp(10) })
            val symRow = k.hbox()
            symRow.addView(fSym, lp(k.dp(72), WRAP))
            symRow.addView(symName, lp(0, WRAP, 1f).apply { leftMargin = k.dp(10) })
            symRow.addView(k.key(tr("CHOISIR"), small = true) { pickSymbol() })
            addView(row(Pair(tr("Symbole (table + code)"), symRow)), lp().apply { bottomMargin = k.dp(10) })
            addView(row(Pair(tr("Commentaire de balise"), fComment)), lp().apply { bottomMargin = k.dp(10) })
            addView(row(Pair(tr("Chemin (relais)"), fPath)))
            addView(k.note(tr("SSID courants : 0 station fixe, 7 portatif, 9 véhicule. Chemin habituel : WIDE1-1,WIDE2-1 (vide = défaut).")))
        })
        addView(k.card().apply {
            addView(k.label(tr("Balise")), lp().apply { bottomMargin = k.dp(8) })
            addView(row(Pair(tr("Intervalle (secondes, par pas de 10)"), fInterval)), lp().apply { bottomMargin = k.dp(8) })
            addView(swShare)
            addView(swSmart)
            addView(k.text(tr("Format des trames du poste"), 12.5f, Col.MUTED), lp().apply { topMargin = k.dp(8); bottomMargin = k.dp(4) })
            addView(fmt)
        })
        addView(k.card().apply {
            addView(k.label("PTT"), lp().apply { bottomMargin = k.dp(8) })
            addView(swPttPos)
            addView(swPttId)
            addView(row(Pair(tr("Texte d'identification"), fPttId)), lp().apply { topMargin = k.dp(6) })
        })
        addView(k.card().apply {
            addView(k.label(tr("Avancé")), lp().apply { bottomMargin = k.dp(8) })
            addView(swVolt)
            addView(swCheck)
            addView(row(Pair(tr("Relais max."), fFwd), Pair(tr("Durée de vie"), fTtl)), lp().apply { topMargin = k.dp(6) })
        })
        addView(k.card().apply {
            addView(setStatus, lp().apply { bottomMargin = k.dp(10) })
            addView(k.key(tr("ENREGISTRER DANS LE POSTE"), primary = true) { save() })
            addView(k.key(tr("ANNULER LES MODIFICATIONS"), small = true) {
                dirty = false; shownSet = null; shownPath = null; k.err(engine?.aprsTx?.reload())
            }, lp().apply { topMargin = k.dp(8) })
            addView(k.note(tr("Les réglages sont écrits dans la mémoire du poste, puis relus pour vérification.")))
        })
        addView(k.card().apply {
            addView(k.label("HTMod"))
            addView(swSoft)
        })
    })

    private val body = FrameLayout(act)
    private val tabs = k.choice(listOf(tr("TRAFIC"), tr("ÉMISSION"), tr("RÉGLAGES")), 0) { i -> showPart(i) }

    override val view: View = k.vbox().apply {
        addView(tabs, lp().apply { setMargins(k.dp(12), k.dp(10), k.dp(12), 0) })
        addView(body, lp(MATCH, 0, 1f))
        showPart(0)
    }

    private fun showPart(i: Int) {
        body.removeAllViews()
        body.addView(when (i) { 0 -> traffic; 1 -> tx; else -> settings }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun showSymName() {
        val s = fSym.text.toString()
        symName.text = when (s.length) {
            2 -> Aprs.symbolName(s[0], s[1])
            0 -> tr("(aucun, /[ par défaut)")
            else -> tr("2 caractères : table puis code")
        }
    }

    private fun pickSymbol() {
        val codes = listOf("/[", "/>", "/k", "/v", "/u", "/j", "/<", "/b", "/R", "/U", "/-", "/y", "/r", "/#", "/&", "/_",
            "/'", "/X", "/O", "/s", "/Y", "/a", "/f", "/P", "/l", "/n", "\\k", "\\S")
        val names = codes.map { it + "   " + Aprs.symbolName(it[0], it[1]) }.toTypedArray()
        k.dialog().setTitle(tr("Symbole")).setItems(names) { _, i -> fSym.setText(codes[i]) }.setNegativeButton(tr("ANNULER"), null).show()
    }

    private fun fill(a: Radio.AprsSettings, path: String?) {
        filling = true
        fCall.setText(a.callsign)
        fSsid.setText(a.ssid.toString())
        fSym.setText(a.symbol)
        fComment.setText(a.beacon)
        fPath.setText(path ?: "")
        fInterval.setText(a.intervalS.toString())
        swShare.on = a.shareLocation
        swSmart.on = a.smartBeacon
        fmt.set(if (a.packetFormat == 1) 1 else 0)
        swPttPos.on = a.sendLocationOnPtt
        swPttId.on = a.sendIdOnPtt
        fPttId.setText(a.pttIdInfo)
        swVolt.on = a.sendVoltage
        swCheck.on = a.allowPositionCheck
        fFwd.setText(a.maxFwdTimes.toString())
        fTtl.setText(a.timeToLive.toString())
        filling = false
        showSymName()
    }

    /** Texte ASCII imprimable (le poste ne stocke pas les accents). */
    private fun ascii(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").filter { it in ' '..'~' }.trim()

    private fun result(s: String, c: Int) {
        setStatus.text = s
        setStatus.setTextColor(c)
        resultUntil = System.currentTimeMillis() + 10_000
    }

    private fun save() {
        val e = engine ?: return
        val r = e.radio
        if (!r.isRunning) { k.alert(tr("Connectez d'abord le poste.")); return }
        if (r.aprsSettings() == null) { r.readAprsSettings(); k.alert(tr("Réglages APRS du poste pas encore lus, réessayez dans un instant.")); return }
        fun int(f: EditText, lo: Int, hi: Int, name: String): Int? {
            val v = f.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            if (v == null || v < lo || v > hi) { k.alert(name + tr(" : valeur entre ") + lo + tr(" et ") + hi + "."); return null }
            return v
        }
        val call = fCall.text.toString().trim().uppercase(Locale.ROOT)
        if (!call.matches(Regex("[A-Z0-9]{0,6}"))) { k.alert(tr("Indicatif : 6 lettres ou chiffres au plus, sans le SSID.")); return }
        val ssid = int(fSsid, 0, 15, "SSID") ?: return
        val sym = fSym.text.toString().trim()
        if (sym.isNotEmpty() && (sym.length != 2 || ascii(sym) != sym)) { k.alert(tr("Symbole : 2 caractères (table puis code), ex. /[ ou />.")); return }
        val path = fPath.text.toString().trim().uppercase(Locale.ROOT).replace(Regex("\\s+"), "")
        if (path.isNotEmpty() && !path.matches(Regex("[A-Z0-9]{1,6}(-[0-9]{1,2})?(,[A-Z0-9]{1,6}(-[0-9]{1,2})?){0,7}"))) {
            k.alert(tr("Chemin : relais séparés par des virgules, ex. WIDE1-1,WIDE2-1.")); return
        }
        val interval = int(fInterval, 0, 2550, tr("Intervalle")) ?: return
        val fwd = int(fFwd, 0, 15, tr("Relais max.")) ?: return
        val ttl = int(fTtl, 0, 15, tr("Durée de vie")) ?: return
        val a = Radio.AprsSettings().apply {
            callsign = call
            this.ssid = ssid
            symbol = sym
            beacon = ascii(fComment.text.toString())
            intervalS = interval / 10 * 10
            shareLocation = swShare.on
            smartBeacon = swSmart.on
            packetFormat = fmt.index
            sendLocationOnPtt = swPttPos.on
            sendIdOnPtt = swPttId.on
            pttIdInfo = ascii(fPttId.text.toString())
            sendVoltage = swVolt.on
            allowPositionCheck = swCheck.on
            maxFwdTimes = fwd
            timeToLive = ttl
        }
        k.confirm(tr("Enregistrer dans le poste ?"), a.source().ifEmpty { tr("(pas d'indicatif)") } + "  " + a.symbol + "\n" +
            tr("Intervalle ") + a.intervalS + " s · " + (if (a.packetFormat == 1) "APRS" else "BSS") +
            (if (path.isEmpty()) "" else "\n" + path), tr("ENREGISTRER")) {
            val err = e.aprsTx.saveSettings(a, path)
            if (err != null) { k.alert(err); return@confirm }
            savedFrom = r.aprsSettings()
            dirty = false
            result(tr("Enregistrement dans le poste…"), Col.AMBER)
            resultUntil = Long.MAX_VALUE
        }
    }

    private fun refreshSettings(e: Engine) {
        val r = e.radio
        val a = r.aprsSettings()
        val p = r.aprsPath()
        if (a != null && !dirty && (a !== shownSet || p != shownPath)) { shownSet = a; shownPath = p; fill(a, p) }
        val msg = r.takeAprsWriteMsg()
        if (msg != null) { savedFrom = null; result(msg, Col.RED); return }
        if (savedFrom != null && a != null && a !== savedFrom) {
            savedFrom = null
            result(tr("Réglages enregistrés et relus dans le poste."), Col.GREEN)
            return
        }
        if (savedFrom != null && !r.isRunning) savedFrom = null
        if (savedFrom == null && System.currentTimeMillis() > resultUntil) {
            setStatus.setTextColor(if (dirty) Col.AMBER else Col.MUTED)
            setStatus.text = if (!r.isRunning) tr("Poste non connecté.") else if (a == null) tr("Réglages APRS pas encore lus…")
                else if (dirty) tr("Modifications non enregistrées.") else tr("Réglages lus dans le poste.")
        }
        swSoft.on = Prefs.getBoolean("swAprs", true)
    }

    private fun detail(r: Engine.AprsRow) {
        val b = k.vbox(k.dp(20))
        b.addView(k.text(r.type + "  ·  " + tf.format(Date(r.time)) + "  ·  " + r.origin, 13f, Col.MUTED, mono = true))
        if (r.pos.isNotEmpty()) b.addView(k.text(r.pos, 15f, Col.TEXT, mono = true), lp().apply { topMargin = k.dp(8) })
        if (r.info.isNotEmpty()) b.addView(k.text(r.info, 15f, Col.TEXT2), lp().apply { topMargin = k.dp(8) })
        b.addView(k.text(r.tnc2, 13f, Col.TEXT2, mono = true).apply {
            setTextIsSelectable(true)
            setPadding(k.dp(10), k.dp(10), k.dp(10), k.dp(10))
            background = round(Col.WELL, k.dp(10).toFloat(), k.dp(1), Col.EDGE)
        }, lp().apply { topMargin = k.dp(12) })
        val d = k.dialog().setTitle(r.name).setView(k.scroll(b)).setPositiveButton(tr("FERMER"), null)
        if (r.mapKey != null) d.setNeutralButton(tr("VOIR SUR LA CARTE")) { _, _ -> act.showOnMap(r.mapKey) }
        d.show()
    }

    private fun send() {
        val a = engine?.aprsTx ?: return
        val info = infoField.text.toString()
        Prefs.put("aprsTxInfo", info)
        k.confirm(tr("Émettre la trame APRS ?"), (if (info.isBlank()) tr("Balise de position") else info) + "\n\n" +
            tr("Je confirme être radioamateur et émettre sur une fréquence autorisée."), tr("ÉMETTRE")) { k.err(a.send(info)) }
    }

    private fun auto(on: Boolean) {
        val a = engine?.aprsTx ?: return
        if (!on) { a.setAuto(false); return }
        k.dialog().setTitle("APRS").setMessage(tr("Balise automatique : une position toutes les ") + a.intervalText() + tr(", tant que HTMod est connecté.\nContinuer ?"))
            .setNegativeButton(tr("ANNULER")) { _, _ -> autoSw.on = false }
            .setPositiveButton("OK") { _, _ -> val err = a.setAuto(true); if (err != null) { autoSw.on = false; k.alert(err) } }
            .setOnCancelListener { autoSw.on = false }
            .show()
    }

    override fun refresh() {
        val e = engine ?: return
        rows = e.aprsRows()
        adapter.notifyDataSetChanged()
        header.text = rows.size.toString() + tr(" paquet(s) · ") + e.map.count(MapStore.KIND_APRS) + tr(" station(s) sur la carte")
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        val a = e.aprsTx
        val ps = a.params()
        val txt = ps.joinToString("\n") { it.first + it.second }
        if (txt != paramsText) {
            paramsText = txt
            params.removeAllViews()
            for ((t, v) in ps) {
                val row = k.hbox(Gravity.TOP)
                if (t.isNotEmpty()) row.addView(k.text(t, 13f, Col.MUTED), lp(k.dp(104), WRAP))
                row.addView(k.text(v, 13.5f, Col.TEXT2), lp(0, WRAP, 1f))
                params.addView(row, lp().apply { bottomMargin = k.dp(4) })
            }
        }
        txStatus.text = a.status
        txStatus.setTextColor(a.statusColor)
        sendKey.setLabel(if (a.waiting) tr("EN ATTENTE DU CANAL…") else tr("ÉMETTRE TRAME"))
        autoSw.on = a.auto
        refreshSettings(e)
    }
}
