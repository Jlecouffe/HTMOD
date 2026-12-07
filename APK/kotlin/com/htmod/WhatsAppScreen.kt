/*
 * HTMOD Android : PLUS > WhatsApp : liaison du telephone par code (sans QR code), groupe destinataire,
 * envoi automatique des messages POCSAG (filtre des RIC, details), message de test.
 */
package com.htmod

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View

class WhatsAppScreen(act: MainActivity) : Screen(act) {
    override val title = "WhatsApp"
    private val state = k.text(" ", 14f, Col.TEXT2)
    private val phone = k.field(Prefs.get("waPhone", ""), tr("Votre numéro WhatsApp (ex. +33 6 12 34 56 78)"),
        InputType.TYPE_CLASS_PHONE, mono = true)
    private val code = k.text("", 34f, Col.AMBER, bold = true, mono = true).apply { gravity = Gravity.CENTER; letterSpacing = 0.12f }
    private val pairInfo = k.text("", 13f, Col.MUTED)
    private val codeBox = k.well().apply {
        addView(code, lp())
        addView(k.text(tr("Dans WhatsApp : Réglages › Appareils connectés › Connecter un appareil › « Connecter avec le numéro de téléphone » (en bas de l'écran du QR code), puis tapez ce code. Il est déjà copié : un appui long pour le coller."), 13f, Col.TEXT2),
            lp().apply { topMargin = k.dp(6) })
        addView(k.key(tr("OUVRIR WHATSAPP"), primary = true, small = true) { openWhatsApp() }, lp().apply { topMargin = k.dp(10) })
        visibility = View.GONE
    }
    private val pairKey = k.key(tr("OBTENIR LE CODE DE LIAISON"), primary = true, small = true) { pair() }
    private val unlinkKey = k.key(tr("DÉLIER LE TÉLÉPHONE"), small = true) {
        k.confirm("WhatsApp", tr("Délier HTMod de votre compte WhatsApp ?"), tr("DÉLIER")) { engine?.wa?.logout()?.let { k.alert(it) } }
    }
    private val group = k.text("", 15f, Col.TEXT, bold = true)
    private val on = k.switchRow(tr("Envoyer chaque message POCSAG reçu vers le groupe"), Prefs.getBoolean("waOn", false)) { engine?.wa?.setEnabled(it) }
    private val det = k.switchRow(tr("Ajouter l'heure, le RIC, la fonction et le débit au message"), Prefs.getBoolean("waDetails", true)) { engine?.wa?.details = it }
    private val rics = k.field(Prefs.get("waRics", ""), tr("RIC à transmettre (vide = tous ; ex. 25814, 25800-25899)"), mono = true).apply {
        setOnFocusChangeListener { _, f -> if (!f) engine?.wa?.rics = text.toString() }
    }
    private var shownCode = ""

    override val view: View = k.scroll(k.vbox(k.dp(12)).apply {
        addView(k.card().apply {
            addView(k.label(tr("Liaison du téléphone")), lp().apply { bottomMargin = k.dp(8) })
            addView(state)
            addView(k.note(tr("Gratuit, sans QR code : HTMod devient un « appareil connecté » de votre WhatsApp. Indiquez votre numéro, touchez OBTENIR LE CODE puis tapez le code dans WhatsApp. Client WhatsApp non officiel (bibliothèque libre whatsmeow) : usage personnel et modéré conseillé.")))
            addView(phone, lp().apply { topMargin = k.dp(10) })
            addView(pairKey, lp().apply { topMargin = k.dp(8) })
            addView(pairInfo, lp().apply { topMargin = k.dp(6) })
            addView(codeBox, lp().apply { topMargin = k.dp(8) })
            addView(unlinkKey, lp().apply { topMargin = k.dp(8) })
        })
        addView(k.card().apply {
            addView(k.label(tr("Groupe destinataire")), lp().apply { bottomMargin = k.dp(8) })
            addView(group)
            addView(k.key(tr("CHOISIR LE GROUPE"), small = true) { chooseGroup() }, lp().apply { topMargin = k.dp(8) })
        })
        addView(k.card().apply {
            addView(k.label(tr("Messages POCSAG")), lp().apply { bottomMargin = k.dp(4) })
            addView(on)
            addView(det)
            addView(rics, lp().apply { topMargin = k.dp(6) })
            addView(k.key(tr("ENVOYER UN TEST"), small = true) { test() }, lp().apply { topMargin = k.dp(8) })
        })
    })

    private fun pair() {
        val wa = engine?.wa ?: return
        rics.clearFocus()
        val num = phone.text.toString()
        if (num.isBlank()) { k.alert(tr("Indiquez d'abord votre numéro WhatsApp.")); return }
        shownCode = ""
        Thread({
            val err = wa.pair(num)
            if (err != null) act.runOnUiThread { k.alert(err) }
        }, "htmod-whatsapp-code").start()
    }

    private fun openWhatsApp() {
        for (p in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            val i = act.packageManager.getLaunchIntentForPackage(p) ?: continue
            try { act.startActivity(i); return } catch (e: Exception) {}
        }
        k.alert(tr("WhatsApp n'est pas installé sur ce téléphone."))
    }

    private fun chooseGroup() {
        val wa = engine?.wa ?: return
        if (!wa.linked) { k.alert(tr("Reliez d'abord le téléphone à WhatsApp (code de liaison).")); return }
        k.toast(tr("Lecture des groupes…"))
        Thread({
            try {
                val gs = wa.groups()
                act.runOnUiThread {
                    if (gs.isEmpty()) { k.alert(tr("Aucun groupe sur ce compte WhatsApp.")); return@runOnUiThread }
                    k.pick(tr("Groupe destinataire"), gs.map { it.toString() }) { i ->
                        wa.setChat(gs[i])
                        if (!wa.enabled) { wa.setEnabled(true); on.on = true } // groupe choisi : l'envoi demarre
                        refresh()
                    }
                }
            } catch (e: Exception) {
                val m = e.cause?.message ?: e.message
                act.runOnUiThread { k.alert(tr("Liste impossible : ") + m) }
            }
        }, "htmod-whatsapp-groupes").start()
    }

    private fun test() {
        val wa = engine?.wa ?: return
        wa.rics = rics.text.toString()
        if (!wa.ready) { k.alert(tr("Reliez le téléphone et choisissez un groupe d'abord.")); return }
        k.toast(tr("Envoi du message de test…"))
        Thread({
            val err = wa.sendNow(tr("📟 HTMod : test de l'envoi des messages POCSAG vers ce groupe."))
            act.runOnUiThread { if (err == null) k.toast(tr("Message de test envoyé au groupe")) else k.alert(tr("Échec : ") + err) }
        }, "htmod-whatsapp-test").start()
    }

    override fun refresh() {
        val wa = engine?.wa ?: return
        state.text = wa.status()
        state.setTextColor(if (wa.linked) Col.GREEN else Col.AMBER)
        pairKey.visibility = if (wa.linked) View.GONE else View.VISIBLE
        phone.visibility = pairKey.visibility
        unlinkKey.visibility = if (wa.linked) View.VISIBLE else View.GONE
        pairInfo.text = if (wa.linked) "" else wa.pairState
        val c = if (wa.linked) "" else wa.pairCode
        codeBox.visibility = if (c.isEmpty()) View.GONE else View.VISIBLE
        if (c != shownCode) {
            shownCode = c
            code.text = c
            if (c.isNotEmpty()) (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("WhatsApp", c.replace("-", "")))
        }
        group.text = if (wa.chat.isEmpty()) tr("(aucun)") else wa.chatName.ifEmpty { wa.chat }
        on.on = wa.enabled
    }
}
