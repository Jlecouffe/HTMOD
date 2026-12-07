/*
 * HTMOD Android : service de premier plan qui porte le moteur (liaison Bluetooth, decodeurs) : HTMod
 * continue de recevoir et de decoder ecran eteint, appli fermee ou retiree des applis recentes.
 * Notification permanente (etat de la liaison, touche QUITTER) ; fenetre surgissante a chaque message
 * POCSAG ; notifications des autres decodages.
 */
package com.htmod

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicInteger

class HtService : Service(), Engine.Ui {
    private val nextId = AtomicInteger(100)
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var state = ""
    private val pocsagLock = Any()
    private val pocsagIds = ArrayList<Int>()
    private val pocsagLines = ArrayList<String>()
    private var lastPocsagMs = 0L

    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RUN, tr("HTMod actif"), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DEC, tr("Décodages (APRS, SSTV, sondes…)"), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, tr("Alertes SARSAT"), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_POCSAG, tr("Messages POCSAG reçus"), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 120, 250)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        state = tr("Déconnecté")
        val n = runNotification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(ID_RUN, n)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "htmod:liaison").apply {
            setReferenceCounted(false)
            acquire()
        }
        if (engine == null) {
            val e = Engine(this, this)
            engine = e
            e.autoConnect()
        }
    }

    private fun openApp(req: Int, extra: PocsagMsg? = null): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (extra != null) i.putExtra(EXTRA_POCSAG, extra.id)
        return PendingIntent.getActivity(this, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun runNotification(): Notification {
        val quit = PendingIntent.getService(this, 1, Intent(this, HtService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("HTMod")
            .setContentText(state)
            .setStyle(Notification.BigTextStyle().bigText(state))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openApp(0))
            .addAction(Notification.Action.Builder(null, tr("QUITTER"), quit).build())
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_QUIT) { quit(); return START_NOT_STICKY }
        if (intent?.action == ACTION_POCSAG_SEEN) pocsagSeen(false) // resume efface par l'utilisateur
        return START_STICKY
    }

    /** Arret complet : liaison fermee, service et appli termines. */
    fun quit() {
        Prefs.putBoolean("wasConnected", false)
        val e = engine
        engine = null
        e?.shutdown()
        MainActivity.finishAll()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ Engine.Ui

    override fun notify(title: String, text: String, alert: Boolean) {
        val n = Notification.Builder(this, if (alert) CH_ALERT else CH_DEC)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(2))
            .build()
        try { getSystemService(NotificationManager::class.java).notify(nextId.incrementAndGet(), n) } catch (e: SecurityException) {}
    }

    /**
     * Message POCSAG, notifications regroupees : chaque message a sa notification (silencieuse) dans le
     * groupe POCSAG, et un resume « N messages POCSAG » porte la fenetre surgissante et le son. Une rafale
     * ne sonne qu'une fois : nouvelle alerte seulement apres POCSAG_QUIET_MS sans message. Toucher un
     * message ouvre sa fiche, toucher le resume ouvre la liste ; ouvrir l'onglet POCSAG remet tout a zero.
     */
    override fun pocsag(m: PocsagMsg) {
        val id = nextId.incrementAndGet()
        val nm = getSystemService(NotificationManager::class.java)
        val n = Notification.Builder(this, CH_POCSAG)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("POCSAG RIC " + m.ric + " · " + m.func)
            .setContentText(m.text)
            .setSubText(m.rate + " · " + m.time)
            .setStyle(Notification.BigTextStyle().bigText(m.text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setGroup(GROUP_POCSAG)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setContentIntent(openApp(id, m))
            .build()
        val count: Int
        val lines: List<String>
        val alert: Boolean
        synchronized(pocsagLock) {
            pocsagIds.add(id)
            pocsagLines.add(m.time + "  " + m.ric + "  " + m.text.replace('\n', ' '))
            while (pocsagLines.size > 6) pocsagLines.removeAt(0)
            count = pocsagIds.size
            lines = ArrayList(pocsagLines)
            val now = System.currentTimeMillis()
            alert = now - lastPocsagMs > POCSAG_QUIET_MS
            lastPocsagMs = now
        }
        val title = if (count == 1) "POCSAG RIC " + m.ric + " · " + m.func else String.format(tr("%d messages POCSAG"), count)
        val inbox = Notification.InboxStyle().setBigContentTitle(title)
        for (l in lines.asReversed()) inbox.addLine(l)
        if (count > lines.size) inbox.setSummaryText(String.format(tr("+ %d autres"), count - lines.size))
        val sum = Notification.Builder(this, CH_POCSAG)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(if (count == 1) m.text else lines.last())
            .setSubText(m.rate + " · " + m.time)
            .setStyle(if (count == 1) Notification.BigTextStyle().bigText(m.text) else inbox)
            .setNumber(count)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setGroup(GROUP_POCSAG)
            .setGroupSummary(true)
            .setOnlyAlertOnce(!alert)
            .setAutoCancel(true)
            .setContentIntent(if (count == 1) openApp(id, m) else openPocsagList())
            .setDeleteIntent(PendingIntent.getService(this, 3, Intent(this, HtService::class.java).setAction(ACTION_POCSAG_SEEN),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        try {
            nm.notify(id, n)
            nm.notify(ID_POCSAG_SUM, sum)
        } catch (e: SecurityException) {}
        MainActivity.current()?.let { a -> a.runOnUiThread { a.onPocsag(m) } }
    }

    /** Resume touche avec plusieurs messages : liste POCSAG de l'appli. */
    private fun openPocsagList(): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_POCSAG, "")
        return PendingIntent.getActivity(this, 4, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Messages vus (onglet POCSAG ouvert ou resume efface) : notifications retirees, compteur a zero. */
    private fun pocsagSeen(cancel: Boolean) {
        val ids: List<Int>
        synchronized(pocsagLock) {
            ids = ArrayList(pocsagIds)
            pocsagIds.clear()
            pocsagLines.clear()
        }
        if (!cancel) return
        val nm = getSystemService(NotificationManager::class.java)
        for (i in ids) nm.cancel(i)
        nm.cancel(ID_POCSAG_SUM)
    }

    override fun status(text: String) {
        if (text == state) return
        state = text
        try { getSystemService(NotificationManager::class.java).notify(ID_RUN, runNotification()) } catch (e: SecurityException) {}
    }

    override fun askMic() {
        MainActivity.current()?.let { a -> a.runOnUiThread { a.askMic() } }
    }

    companion object {
        const val ACTION_QUIT = "com.htmod.QUITTER"
        const val EXTRA_POCSAG = "com.htmod.pocsag"
        private const val CH_RUN = "htmod_service"
        private const val CH_DEC = "htmod_decodages"
        private const val CH_ALERT = "htmod_alertes"
        private const val CH_POCSAG = "htmod_pocsag_alerte"
        private const val ACTION_POCSAG_SEEN = "com.htmod.POCSAG_VUS"
        private const val ID_RUN = 1
        private const val ID_POCSAG_SUM = 2
        private const val GROUP_POCSAG = "htmod_pocsag"
        /** Silence apres lequel un nouveau message POCSAG sonne et surgit de nouveau. */
        private const val POCSAG_QUIET_MS = 30_000L
        @Volatile var engine: Engine? = null
            private set
        @Volatile private var instance: HtService? = null

        fun start(c: Context) { c.startForegroundService(Intent(c, HtService::class.java)) }

        /** Onglet POCSAG ouvert : messages consideres comme lus, notifications retirees. */
        fun pocsagSeen() { instance?.pocsagSeen(true) }

        /** Changement de langue : moteur recree dans la nouvelle langue (la liaison est rouverte). */
        fun restartEngine() {
            val s = instance ?: return
            Thread({
                val e = engine
                engine = null
                e?.shutdown()
                Tr.reload()
                val n = Engine(s, s)
                engine = n
                n.autoConnect()
                MainActivity.current()?.let { a -> a.runOnUiThread { a.recreate() } }
            }, "htmod-redemarrage").start()
        }
    }
}
