/*
 * HTMOD Android : fenetre de l'appli (interface native pour telephone) : barre du haut (liaison, son),
 * onglets en bas RADIO / POCSAG / CARTE / APRS / PLUS (canaux, decodages, bandscope, SSTV, satellites,
 * journal, reglages). Demande les autorisations puis demarre le service HtService.
 */
package com.htmod

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var k: K
    private lateinit var content: FrameLayout
    private lateinit var titleView: TextView
    private lateinit var backKey: TextView
    private lateinit var linkChip: Chip
    private lateinit var soundKey: Key
    private val tabs = ArrayList<Triple<String, IconView, TextView>>()
    private val screens = HashMap<String, Screen>()
    private var current: Screen? = null
    private var currentTab = "radio"
    private var subOf: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var pendingPocsag: String? = null
    private val tick = object : Runnable {
        override fun run() {
            try { refresh() } catch (e: Exception) { android.util.Log.w("HTMod", "interface : $e") }
            handler.postDelayed(this, 450)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this)
        ref = WeakReference(this)
        k = K(this)
        window.statusBarColor = Col.BG
        window.navigationBarColor = Col.BG
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (!Tr.known(Prefs.get("lang", ""))) { setContentView(languageChooser()); return }
        if (!Licence.ok()) { setContentView(keyScreen()); return }
        setContentView(build())
        pendingPocsag = intent?.getStringExtra(HtService.EXTRA_POCSAG)
        askPermissions()
    }

    /**
     * Premier lancement apres l'installation : choix de la langue, avant les autorisations. La langue du
     * telephone est mise en avant ; le choix est enregistre puis la fenetre est reconstruite dans cette langue
     * (modifiable ensuite dans PLUS > Reglages).
     */
    private fun languageChooser(): View {
        val box = k.vbox(k.dp(28)).apply { gravity = Gravity.CENTER; setBackgroundColor(Col.BG) }
        val brand = k.hbox(Gravity.CENTER)
        brand.addView(k.text("HT", 44f, Col.TEXT, bold = true))
        brand.addView(k.text("MOD", 44f, Col.AMBER, bold = true))
        box.addView(brand, lp().apply { bottomMargin = k.dp(14) })
        for (s in listOf("Choisissez votre langue", "Choose your language", "Scegli la lingua"))
            box.addView(k.text(s, 15f, Col.TEXT2).apply { gravity = Gravity.CENTER }, lp())
        box.addView(View(this), lp(MATCH, k.dp(28)))
        val sys = Locale.getDefault().language
        val flags = mapOf("fr" to "🇫🇷", "en" to "🇬🇧", "it" to "🇮🇹")
        for (l in Tr.LANGS) {
            val code = l[0]
            box.addView(k.key((flags[code] ?: "") + "   " + l[1], primary = code == sys) {
                Tr.save(code)
                if (HtService.engine != null) HtService.restartEngine() // service deja lance : moteur dans la langue choisie
                else { Tr.reload(); recreate() }
            }, lp().apply { bottomMargin = k.dp(12) })
        }
        return box
    }

    /** Version « free » : cle d'activation demandee apres le choix de la langue, avant tout le reste. */
    private fun keyScreen(): View {
        val box = k.vbox(k.dp(28)).apply { gravity = Gravity.CENTER; setBackgroundColor(Col.BG) }
        val brand = k.hbox(Gravity.CENTER)
        brand.addView(k.text("HT", 44f, Col.TEXT, bold = true))
        brand.addView(k.text("MOD", 44f, Col.AMBER, bold = true))
        box.addView(brand, lp().apply { bottomMargin = k.dp(14) })
        box.addView(k.text(tr("Clé d'activation"), 20f, Col.TEXT, bold = true).apply { gravity = Gravity.CENTER }, lp())
        box.addView(k.text(tr("Cette version de HTMod demande une clé d'activation. Saisissez la clé qui vous a été transmise."), 14f, Col.TEXT2)
            .apply { gravity = Gravity.CENTER }, lp().apply { topMargin = k.dp(8); bottomMargin = k.dp(20) })
        val field = k.field(hint = "HTM-XXXX-XXXX-XXXX", mono = true,
            type = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        box.addView(field, lp().apply { bottomMargin = k.dp(12) })
        val err = k.text("", 13.5f, Col.RED).apply { gravity = Gravity.CENTER }
        box.addView(k.key(tr("ACTIVER"), primary = true) {
            if (Licence.activate(field.text.toString())) {
                k.toast(tr("HTMod est activé"))
                recreate()
            } else err.text = tr("Clé invalide : vérifiez la saisie.")
        }, lp())
        box.addView(err, lp().apply { topMargin = k.dp(12) })
        return box
    }

    private fun build(): View {
        val root = k.vbox().apply { setBackgroundColor(Col.BG) }
        // barre du haut
        val top = k.hbox().apply { setPadding(k.dp(12), k.dp(8), k.dp(12), k.dp(8)) }
        backKey = k.text("‹", 30f, Col.AMBER, bold = true).apply {
            setPadding(k.dp(4), 0, k.dp(14), k.dp(2))
            visibility = View.GONE
            setOnClickListener { back() }
        }
        top.addView(backKey)
        val brand = k.hbox()
        brand.addView(k.text("HT", 24f, Col.TEXT, bold = true))
        brand.addView(k.text("MOD", 24f, Col.AMBER, bold = true))
        titleView = k.text("", 20f, Col.TEXT, bold = true).apply { visibility = View.GONE }
        top.addView(brand)
        top.addView(titleView)
        top.addView(View(this), lp(0, 1, 1f))
        linkChip = k.chip()
        linkChip.setOnClickListener { showTab("radio") }
        top.addView(linkChip)
        soundKey = k.key("🔇", small = true) {
            val e = HtService.engine ?: return@key
            e.listen = !e.listen
            k.toast(if (e.listen) tr("Son du poste sur le haut-parleur du téléphone") else tr("Son coupé"))
        }
        top.addView(soundKey, lp(WRAP, WRAP).apply { leftMargin = k.dp(8) })
        root.addView(top)
        // contenu
        content = FrameLayout(this)
        root.addView(content, lp(MATCH, 0, 1f))
        // onglets du bas
        val nav = k.hbox(Gravity.CENTER).apply {
            setBackgroundColor(Col.CARD)
            setPadding(0, k.dp(6), 0, k.dp(6))
        }
        for ((id, icon, label) in listOf(Triple("radio", "radio", "RADIO"), Triple("pocsag", "pager", "POCSAG"),
            Triple("carte", "pin", tr("CARTE")), Triple("aprs", "list", "APRS"), Triple("plus", "grid", tr("PLUS")))) {
            val col = k.vbox().apply { gravity = Gravity.CENTER_HORIZONTAL; setOnClickListener { showTab(id) } }
            val iv = IconView(this, icon)
            col.addView(iv, lp(k.dp(26), k.dp(26)))
            val tv = k.text(label, 11f, Col.MUTED, bold = true)
            col.addView(tv, lp(WRAP, WRAP))
            nav.addView(col, lp(0, WRAP, 1f))
            tabs.add(Triple(id, iv, tv))
        }
        root.addView(nav)
        return root
    }

    // ------------------------------------------------------------------ Navigation

    private fun screen(id: String): Screen = screens.getOrPut(id) {
        when (id) {
            "radio" -> RadioScreen(this)
            "pocsag" -> PocsagScreen(this)
            "carte" -> MapScreen(this)
            "aprs" -> AprsScreen(this)
            "meteo433" -> Meteo433Screen(this)
            "plus" -> MoreScreen(this)
            "canaux" -> ChannelsScreen(this)
            "decodages" -> DetectionsScreen(this)
            "bandscope" -> BandscopeScreen(this)
            "sstv" -> SstvScreen(this)
            "satellites" -> SatScreen(this)
            "journal" -> LogScreen(this)
            "whatsapp" -> WhatsAppScreen(this)
            else -> SettingsScreen(this)
        }
    }

    fun showTab(id: String) {
        subOf = null
        currentTab = id
        if (id == "pocsag") HtService.pocsagSeen()
        show(screen(id))
    }

    /** Onglet CARTE centre sur une epingle (APRS, sonde, SARSAT), fiche ouverte. */
    fun showOnMap(key: String) {
        showTab("carte")
        (screen("carte") as MapScreen).focus(key)
    }

    /** Fiche d'un satellite (depuis la carte ; la touche retour ramene a la carte). */
    fun showSat(s: SatCatalog.Sat) {
        val sc = screen("satellites") as SatScreen
        sc.showSat(s)
        open("satellites")
    }

    /** Sous-ecran de PLUS (touche retour en haut). */
    fun open(id: String) {
        subOf = currentTab
        show(screen(id))
    }

    private fun show(s: Screen) {
        current = s
        content.removeAllViews()
        (s.view.parent as? android.view.ViewGroup)?.removeView(s.view)
        content.addView(s.view, FrameLayout.LayoutParams(MATCH, MATCH))
        val sub = subOf != null
        backKey.visibility = if (sub) View.VISIBLE else View.GONE
        titleView.visibility = if (sub) View.VISIBLE else View.GONE
        (titleView.parent as LinearLayout).getChildAt(1).visibility = if (sub) View.GONE else View.VISIBLE
        titleView.text = s.title
        for ((id, iv, tv) in tabs) {
            val on = id == currentTab
            iv.color = if (on) Col.AMBER else Col.MUTED
            tv.setTextColor(if (on) Col.AMBER else Col.MUTED)
        }
        s.onShow()
        s.refresh()
    }

    private fun back(): Boolean {
        val p = subOf ?: return false
        showTab(p)
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (back()) return
        if (currentTab != "radio") { showTab("radio"); return }
        moveTaskToBack(true) // HTMod continue en arriere-plan (QUITTER dans la notification pour l'arreter)
    }

    private fun refresh() {
        val e = HtService.engine
        if (e == null) { linkChip.set(tr("DÉMARRAGE…"), Col.MUTED); return }
        when {
            e.connected -> linkChip.set(tr("CONNECTÉ"), Col.CYAN)
            e.reconnecting -> linkChip.set(tr("NOUVEL ESSAI…"), Col.AMBER)
            e.radio.isRunning -> linkChip.set(tr("CONNEXION…"), Col.AMBER)
            else -> linkChip.set(tr("HORS LIGNE"), Col.MUTED)
        }
        soundKey.setLabel(if (e.listen) "🔊" else "🔇")
        soundKey.setSel(e.listen)
        current?.refresh()
        pendingPocsag?.let { id ->
            pendingPocsag = null
            showTab("pocsag")
            if (id.isNotEmpty()) (screen("pocsag") as PocsagScreen).showById(id) // vide : resume de plusieurs messages, la liste
        }
    }

    // ------------------------------------------------------------------ POCSAG, autorisations, fichiers

    /** Message POCSAG recu pendant que l'appli est ouverte (la fenetre surgissante est deja affichee). */
    fun onPocsag(m: PocsagMsg) { (screens["pocsag"] as? PocsagScreen)?.refresh() }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        i.getStringExtra(HtService.EXTRA_POCSAG)?.let { pendingPocsag = it }
    }

    private fun askPermissions() {
        val need = ArrayList<String>()
        // « Appareils a proximite » : Android 12 et plus ; jusqu'a Android 11, BLUETOOTH / BLUETOOTH_ADMIN
        // (manifeste) sont accordees a l'installation et ces deux autorisations n'existent pas (toujours refusees)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            need.add(Manifest.permission.BLUETOOTH_CONNECT)
            need.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (!Prefs.getBoolean("micAsked", false)) { need.add(Manifest.permission.RECORD_AUDIO); Prefs.putBoolean("micAsked", true) }
        // position du telephone (carte, satellites, APRS) : redemandee tant qu'elle manque (Android se tait apres deux refus)
        if (!PhoneGps.allowed(this)) { need.add(Manifest.permission.ACCESS_FINE_LOCATION); need.add(Manifest.permission.ACCESS_COARSE_LOCATION) }
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startAll() else requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        if (req == REQ_PERMS || req == REQ_LOC) PhoneGps.start(this)
        if (req == REQ_PERMS) startAll()
    }

    /** Position du telephone (carte, partage WhatsApp, observateur des satellites). */
    fun askLocation() {
        if (PhoneGps.allowed(this)) { PhoneGps.start(this); return }
        if (shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) || !Prefs.getBoolean("locAsked2", false)) {
            Prefs.putBoolean("locAsked2", true)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
            return
        }
        k.dialog().setTitle("HTMod")
            .setMessage(tr("HTMod a besoin de l'autorisation « Position » pour placer le téléphone sur la carte."))
            .setPositiveButton(tr("RÉGLAGES")) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton(tr("ANNULER"), null).show()
    }

    override fun onResume() {
        super.onResume()
        if (started) PhoneGps.start(this)
    }

    override fun onPause() {
        PhoneGps.stop()
        super.onPause()
    }

    private fun startAll() {
        if (!Engine.bluetoothAllowed(this)) {
            k.dialog().setTitle("HTMod")
                .setMessage(tr("HTMod a besoin de l'autorisation « Appareils à proximité » pour se connecter au poste en Bluetooth."))
                .setPositiveButton(tr("RÉESSAYER")) { _, _ -> askPermissions() }
                .setNegativeButton(tr("RÉGLAGES")) { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
                .setCancelable(false).show()
            return
        }
        HtService.start(this)
        PhoneGps.start(this)
        if (!started) {
            started = true
            showTab("radio")
            handler.post(tick)
        }
        if (!Engine.bluetoothOn(this)) {
            try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (e: Exception) {}
        } else askBattery()
    }

    /** Samsung / Android coupent les applis en arriere-plan : exemption d'optimisation de batterie (une fois). */
    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName) || Prefs.getBoolean("batteryAsked", false)) return
        Prefs.putBoolean("batteryAsked", true)
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (e: Exception) {}
    }

    fun askMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    private var fileCallback: ((ByteArray, String) -> Unit)? = null

    /** Choix d'un fichier du telephone (image, WAV...) ; le contenu est lu et passe a onFile. */
    fun pickFile(mime: String, onFile: (ByteArray, String) -> Unit) {
        fileCallback = onFile
        val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
        try { startActivityForResult(Intent.createChooser(i, tr("Choisir un fichier")), REQ_FILE) } catch (e: Exception) { k.alert(e.toString()) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == REQ_FILE) {
            val cb = fileCallback
            fileCallback = null
            val uri = data?.data
            if (res != RESULT_OK || uri == null || cb == null) return
            Thread({
                try {
                    val bytes = contentResolver.openInputStream(uri)!!.use { Net.readAll(it) }
                    val name = uri.lastPathSegment ?: "fichier"
                    runOnUiThread { cb(bytes, name) }
                } catch (e: Exception) {
                    runOnUiThread { k.alert(tr("Fichier illisible : ") + e.message) }
                }
            }, "htmod-fichier").start()
            return
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(req, res, data)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (ref.get() === this) ref = WeakReference(null)
        super.onDestroy()
    }

    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_MIC = 2
        private const val REQ_FILE = 3
        private const val REQ_LOC = 4
        @Volatile private var ref = WeakReference<MainActivity>(null)

        fun current(): MainActivity? = ref.get()

        fun finishAll() { current()?.let { a -> a.runOnUiThread { a.finishAndRemoveTask() } } }
    }
}
