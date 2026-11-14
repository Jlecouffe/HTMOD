/*
 * HTMOD Android : WhatsApp comme la version Windows (WhatsApp.java), gratuit et sans service tiers :
 * le pont wabridge (Go + bibliotheque libre whatsmeow, livre dans l'APK : lib/arm64-v8a/libwabridge.so)
 * relie le telephone au compte WhatsApp comme un « appareil connecte ». Pas de QR code (le telephone ne
 * peut pas se scanner lui-meme) : liaison par code a 8 caracteres a taper dans WhatsApp > Appareils
 * connectes > Connecter un appareil > « Connecter avec le numero de telephone ».
 * Messages POCSAG recus envoyes automatiquement vers un groupe (filtre des RIC, details, doublons
 * ignores 2 min, 3 essais, 1 message par seconde au plus).
 * Session dans le dossier prive de l'appli (files/whatsapp). Memes reglages que Windows (waOn, waChat...).
 */
package com.htmod

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WhatsAppMod(private val host: Engine, ctx: Context) {
    private val app: Context = ctx.applicationContext
    class Group(val id: String, val name: String) { override fun toString() = name.ifEmpty { id } }

    private val exe = File(ctx.applicationInfo.nativeLibraryDir, "libwabridge.so")
    private val dir = File(ctx.filesDir, "whatsapp")
    private val tmp = ctx.cacheDir
    private val queue = LinkedBlockingQueue<String>(500)
    private val recent = LinkedHashMap<String, Long>()
    private val pending = ConcurrentHashMap<String, CompletableFuture<String?>>()
    private val tags = AtomicInteger()
    @Volatile var lastError = ""
        private set
    @Volatile var sent = 0
        private set
    @Volatile private var proc: Process? = null
    private var toBridge: OutputStream? = null
    @Volatile var linked = false
        private set
    @Volatile var connected = false
        private set
    @Volatile var jid = ""
        private set
    /** Code de liaison a taper dans WhatsApp (vide : aucun en cours). */
    @Volatile var pairCode = ""
        private set
    /** Etat de la derniere liaison (texte affiche). */
    @Volatile var pairState = ""
        private set
    @Volatile private var groupAcc: ArrayList<Group>? = null
    @Volatile private var groupsDone: CompletableFuture<List<Group>>? = null
    @Volatile private var stopped = false

    init {
        Thread({ loop() }, "htmod-whatsapp").apply { isDaemon = true; start() }
        // session existante : connexion des le demarrage (etat a jour, envoi pret)
        if (File(dir, "session.db").isFile) Thread({ try { ensureBridge() } catch (e: IOException) { lastError = e.message ?: "?" } }, "htmod-whatsapp-demarrage").start()
    }

    // ------------------------------------------------------------------ Reglages

    val available: Boolean get() = exe.isFile
    val enabled: Boolean get() = Prefs.getBoolean("waOn", false)
    val chat: String get() = Prefs.get("waChat", "")
    val chatName: String get() = Prefs.get("waChatName", "")
    var rics: String
        get() = Prefs.get("waRics", "")
        set(v) = Prefs.put("waRics", v.trim())
    var details: Boolean
        get() = Prefs.getBoolean("waDetails", true)
        set(v) = Prefs.putBoolean("waDetails", v)
    var phone: String
        get() = Prefs.get("waPhone", "")
        set(v) = Prefs.put("waPhone", v.trim())
    /** Pret a envoyer seul (telephone relie et groupe choisi). */
    val ready: Boolean get() = linked && chat.isNotEmpty()

    fun setEnabled(on: Boolean) {
        Prefs.putBoolean("waOn", on)
        if (on) Thread({ try { ensureBridge() } catch (e: IOException) { lastError = e.message ?: "?" } }, "htmod-whatsapp-demarrage").start()
    }

    fun setChat(g: Group) {
        Prefs.put("waChat", g.id)
        Prefs.put("waChatName", g.name)
    }

    /** Etat affiche (reglages WhatsApp). */
    fun status(): String {
        if (!available) return tr("WhatsApp : pont absent de cette version de l'appli")
        if (!linked) return tr("Téléphone non relié à WhatsApp")
        val acc = tr("Relié au compte WhatsApp +") + jid + if (connected) "" else tr(" (connexion…)")
        if (chat.isEmpty()) return acc + "\n" + tr("Aucun groupe choisi")
        return acc + "\n" + tr("Groupe : ") + chatName.ifEmpty { chat } + (if (sent > 0) " · " + sent + tr(" envoyé(s)") else "") +
            if (lastError.isEmpty()) "" else tr(" · erreur : ") + lastError
    }

    // ------------------------------------------------------------------ Pont

    @Synchronized private fun ensureBridge() {
        val p0 = proc
        if (p0 != null && p0.isAlive) return
        if (!exe.isFile) throw IOException(tr("pont WhatsApp absent (") + exe.absolutePath + ")")
        dir.mkdirs()
        val pb = ProcessBuilder(exe.absolutePath, dir.absolutePath).redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        pb.environment()["TMPDIR"] = tmp.absolutePath
        pb.environment()["HOME"] = dir.absolutePath
        pb.environment()["HTMOD_DNS"] = dnsServers() // pas de resolveur DNS pour un programme Go sans cgo sur Android
        val p = pb.start()
        proc = p
        toBridge = p.outputStream
        Thread({ readLoop(p) }, "htmod-whatsapp-pont").apply { isDaemon = true; start() }
    }

    /** Serveurs DNS du reseau actif (Wi-Fi ou donnees mobiles). */
    private fun dnsServers(): String = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress }?.joinToString(",") ?: ""
    } catch (e: Exception) { "" }

    @Synchronized private fun command(o: JSONObject) {
        ensureBridge()
        val out = toBridge ?: throw IOException(tr("pont WhatsApp arrêté"))
        out.write((o.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
        out.flush()
    }

    private fun readLoop(p: Process) {
        try {
            BufferedReader(InputStreamReader(p.inputStream, StandardCharsets.UTF_8)).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    try { onEvent(JSONObject(line)) } catch (e: Exception) {}
                }
            }
        } catch (e: IOException) {}
        linked = false
        connected = false
        for (f in pending.values) f.complete(tr("pont WhatsApp arrêté"))
        pending.clear()
        if (!stopped) host.log(tr("WhatsApp : pont arrêté"))
    }

    private fun onEvent(e: JSONObject) {
        when (e.optString("ev")) {
            "state" -> {
                val was = linked
                linked = e.optString("linked") == "1"
                connected = e.optString("connected") == "1"
                jid = e.optString("jid")
                if (linked && !was) { pairCode = ""; host.log(tr("WhatsApp : téléphone relié au compte +") + jid) }
            }
            "code" -> { pairCode = e.optString("code"); pairState = tr("Tapez ce code dans WhatsApp") }
            "login" -> {
                val r = e.optString("result")
                pairCode = ""
                pairState = if (r == "success") tr("Liaison réussie : choisissez maintenant le groupe")
                    else tr("Liaison non aboutie (") + r + tr(") : demandez un nouveau code")
            }
            "loggedOut" -> { linked = false; connected = false; host.log(tr("WhatsApp : téléphone délié du compte")) }
            "group" -> groupAcc?.add(Group(e.optString("id"), e.optString("name")))
            "groupsEnd" -> groupsDone?.complete(groupAcc ?: emptyList())
            "sent" -> pending.remove(e.optString("tag"))?.complete(null)
            "error" -> {
                val tag = e.optString("tag")
                val msg = e.optString("msg", "?")
                val f = pending.remove(tag)
                when {
                    f != null -> f.complete(msg)
                    tag == "groups" -> groupsDone?.completeExceptionally(Exception(msg))
                    tag == "pair" -> { pairCode = ""; pairState = tr("Code impossible : ") + msg }
                    else -> host.log(tr("WhatsApp : ") + msg)
                }
            }
        }
    }

    /**
     * Liaison par code : numero au format international (33612345678, +33 6 12…, ou 06… pour la France).
     * Le code arrive dans pairCode (quelques secondes) ; renvoie une erreur ou null.
     */
    fun pair(number: String): String? {
        var n = number.replace(Regex("[^0-9+]"), "")
        if (n.startsWith("+")) n = n.substring(1)
        else if (n.startsWith("00")) n = n.substring(2)
        else if (n.length == 10 && n.startsWith("0")) n = "33" + n.substring(1) // numero francais
        n = n.replace("+", "")
        if (n.length < 8 || n.startsWith("0")) return tr("Numéro invalide : indiquez-le avec l'indicatif du pays (ex. +33 6 12 34 56 78).")
        phone = number
        pairCode = ""
        pairState = tr("Demande du code de liaison…")
        return try { command(JSONObject().put("cmd", "pair").put("phone", n)); null } catch (e: IOException) { e.message }
    }

    fun logout(): String? = try { command(JSONObject().put("cmd", "logout")); null } catch (e: IOException) { e.message }

    /** Groupes du compte relie (hors du fil de l'interface). */
    fun groups(): List<Group> {
        groupAcc = ArrayList()
        val f = CompletableFuture<List<Group>>()
        groupsDone = f
        command(JSONObject().put("cmd", "groups"))
        return f.get(40, TimeUnit.SECONDS).sortedBy { it.toString().lowercase(Locale.ROOT) }
    }

    private fun call(o: JSONObject): String? {
        val tag = "m" + tags.incrementAndGet()
        val f = CompletableFuture<String?>()
        pending[tag] = f
        return try {
            command(o.put("tag", tag))
            f.get(60, TimeUnit.SECONDS)
        } catch (e: Exception) {
            pending.remove(tag)
            e.message ?: e.toString()
        }
    }

    /** Envoi immediat d'un texte (hors du fil de l'interface) ; erreur ou null. */
    fun sendNow(text: String, to: String = chat): String? {
        if (to.isEmpty()) return tr("aucun groupe choisi")
        return call(JSONObject().put("cmd", "send").put("to", to).put("text", text))
    }


    // ------------------------------------------------------------------ Messages POCSAG

    /** Message POCSAG recu : mis en file d'attente si l'envoi est actif et le RIC accepte. */
    fun pocsag(m: Pocsag.Message, type: String, body: String, time: String) {
        if (!enabled || chat.isEmpty() || !ricAccepted(rics, m.address)) return
        val text = if (details)
            "📟 POCSAG " + time + "\nRIC " + m.address + " · F" + m.function + " · " + m.baud + " bd" + (if (m.afsk) " AFSK" else "") + " · " + type + "\n" + body
        else body
        val now = System.currentTimeMillis()
        val key = m.address.toString() + "|" + body
        synchronized(recent) {
            val it = recent.entries.iterator()
            while (it.hasNext()) if (now - it.next().value > 120_000) it.remove()
            if (recent.containsKey(key)) return // meme message repete par un autre emetteur
            recent[key] = now
        }
        if (!queue.offer(text)) host.log(tr("WhatsApp : file d'attente pleine, message ignoré"))
    }

    private fun loop() {
        while (!stopped) {
            val text = try { queue.take() } catch (e: InterruptedException) { return }
            var err: String? = null
            for (attempt in 0 until 3) {
                err = sendNow(text)
                if (err == null) break
                try { Thread.sleep(5000L * (attempt + 1)) } catch (e: InterruptedException) { return }
            }
            if (err == null) { sent++; lastError = "" }
            else { lastError = err; host.log(tr("WhatsApp : envoi impossible (") + err + ")") }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { return } // pas plus d'un message par seconde
        }
    }

    /** Arret du service : fin de l'entree du pont (deconnexion propre). */
    fun stop() {
        stopped = true
        try { toBridge?.close() } catch (e: IOException) {}
        val p = proc ?: return
        Thread({ try { if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroy() } catch (e: Exception) {} }, "htmod-whatsapp-arret").start()
    }

    companion object {
        /** RIC acceptes (vide = tous) : liste separee par des virgules ou des espaces, plages « 25800-25899 ». */
        fun ricAccepted(filter: String, ric: Int): Boolean {
            if (filter.isBlank()) return true
            for (p in filter.split(Regex("[,;\\s]+"))) {
                if (p.isEmpty()) continue
                val dash = p.indexOf('-')
                if (dash > 0) {
                    val a = p.substring(0, dash).toIntOrNull() ?: continue
                    val b = p.substring(dash + 1).toIntOrNull() ?: continue
                    if (ric >= Math.min(a, b) && ric <= Math.max(a, b)) return true
                } else if (p.toIntOrNull() == ric) return true
            }
            return false
        }
    }
}
