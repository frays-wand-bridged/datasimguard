package dev.dataguard.simdata

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku
import java.util.concurrent.Executor

/**
 * Service de premier plan qui surveille la SIM data et la remet sur la SIM choisie
 * dès qu'un basculement est détecté.
 *
 * Détection (redondante volontairement) :
 *  - broadcast ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED
 *  - callback « SIM data active changée » (TelephonyCallback / PhoneStateListener)
 *  - changement de la liste des SIM (insertion / retrait / activation)
 *  - contrôle périodique toutes les 20 s (filet de sécurité)
 */
class DataGuardService : Service() {

    companion object {
        const val ACTION_STOP = "dev.dataguard.simdata.STOP"
        const val ACTION_CHECK = "dev.dataguard.simdata.CHECK"
        private const val CH_GUARD = "guard"
        private const val CH_EVENTS = "events"
        private const val NOTIF_ONGOING = 1
        private const val NOTIF_EVENT = 2
        private const val PERIOD_MS = 20_000L
        private const val MAX_ATTEMPTS = 5

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, DataGuardService::class.java))
        }

        fun requestCheck(c: Context) {
            if (Prefs.enabled(c)) {
                ContextCompat.startForegroundService(
                    c, Intent(c, DataGuardService::class.java).setAction(ACTION_CHECK)
                )
            }
        }

        fun stop(c: Context) {
            c.startService(Intent(c, DataGuardService::class.java).setAction(ACTION_STOP))
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var bg: Handler
    private val bgExecutor = Executor { r -> bg.post(r) }

    private lateinit var tm: TelephonyManager
    private lateinit var sm: SubscriptionManager
    private var telephonyCallback: TelephonyCallback? = null
    private var phoneStateListener: PhoneStateListener? = null

    // État de la logique de correction (accédé uniquement sur le thread bg)
    private var attempts = 0
    private var lastFixAt = 0L
    private var gaveUpNotified = false
    private var targetMissingNotified = false
    private var shizukuMissingNotified = false
    private var lastTempActive = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var autoSwitchApplied = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            check("broadcast ${intent.action?.substringAfterLast('.')}")
        }
    }

    private val subsListener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
        override fun onSubscriptionsChanged() {
            autoSwitchApplied = false
            check("liste des SIM modifiée")
        }
    }

    private val periodic = object : Runnable {
        override fun run() {
            doCheck(null)
            bg.postDelayed(this, PERIOD_MS)
        }
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        check("Shizuku connecté")
    }

    // ---------------------------------------------------------------- cycle de vie

    override fun onCreate() {
        super.onCreate()
        createChannels()
        ServiceCompat.startForeground(
            this, NOTIF_ONGOING, ongoingNotification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )

        thread = HandlerThread("DataGuard").apply { start() }
        bg = Handler(thread.looper)
        tm = getSystemService(TelephonyManager::class.java)
        sm = getSystemService(SubscriptionManager::class.java)

        ContextCompat.registerReceiver(
            this, receiver,
            IntentFilter().apply {
                // Constante interne (TelephonyIntents), non exposée dans le SDK public
                addAction("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED")
                addAction(SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_EXPORTED
        )
        sm.addOnSubscriptionsChangedListener(bgExecutor, subsListener)
        registerActiveDataListener()
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)

        EventLog.add("Surveillance démarrée — cible : ${Sims.labelFor(this, Prefs.targetSubId(this))}")
        bg.post(periodic)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CHECK -> {
                attempts = 0; gaveUpNotified = false; autoSwitchApplied = false
                updateOngoing()
                check("demande manuelle")
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        runCatching { sm.removeOnSubscriptionsChangedListener(subsListener) }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) telephonyCallback?.let { tm.unregisterTelephonyCallback(it) }
            else phoneStateListener?.let {
                @Suppress("DEPRECATION") tm.listen(it, PhoneStateListener.LISTEN_NONE)
            }
        }
        Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        bg.removeCallbacksAndMessages(null)
        thread.quitSafely()
        EventLog.add("Surveillance arrêtée")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- détection

    private fun registerActiveDataListener() {
        if (Build.VERSION.SDK_INT >= 31) {
            val cb = object : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
                override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                    doCheck("SIM data active → $subId")
                }
            }
            runCatching { tm.registerTelephonyCallback(bgExecutor, cb); telephonyCallback = cb }
                .onFailure { EventLog.add("Callback télephonie indisponible : ${it.message}") }
        } else {
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener(bgExecutor) {
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                    doCheck("SIM data active → $subId")
                }
            }
            @Suppress("DEPRECATION")
            runCatching { tm.listen(l, PhoneStateListener.LISTEN_ACTIVE_DATA_SUBSCRIPTION_ID_CHANGE); phoneStateListener = l }
        }
    }

    private fun check(reason: String) = bg.post { doCheck(reason) }

    // ---------------------------------------------------------------- correction

    /** reason == null : contrôle périodique silencieux. Toujours exécuté sur le thread bg. */
    private fun doCheck(reason: String?) {
        val target = Prefs.targetSubId(this)
        if (target == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return

        val subs = Sims.active(this)
        if (subs.isNotEmpty() && subs.none { it.subscriptionId == target }) {
            if (!targetMissingNotified) {
                targetMissingNotified = true
                EventLog.add("La SIM cible n'est pas active (retirée ou désactivée) — en attente")
                notifyEvent("SIM cible absente", "La SIM choisie n'est pas active. Correction suspendue.")
            }
            return
        }
        if (targetMissingNotified) {
            targetMissingNotified = false
            EventLog.add("SIM cible de nouveau présente")
        }

        maybeBlockAutoSwitch(subs.map { it.subscriptionId })

        val def = Sims.defaultDataSubId()
        if (def == target) {
            ensureDataOn(target)
            if (attempts > 0) {
                EventLog.add("✔ Data de nouveau sur ${Sims.labelFor(this, target)}")
                notifyEvent("Data rebasculée", "Données mobiles remises sur ${Sims.labelFor(this, target)}")
                attempts = 0; gaveUpNotified = false
            }
            shizukuMissingNotified = false
            reportTemporarySwitch(target)
            return
        }

        // ---- La SIM data par défaut n'est plus la bonne
        val now = SystemClock.elapsedRealtime()
        if (now - lastFixAt < 3_000) {           // laisse le temps au changement précédent
            bg.postDelayed({ doCheck("revérification") }, 3_000)
            return
        }
        if (attempts >= MAX_ATTEMPTS) {
            if (now - lastFixAt < 5 * 60_000) {
                if (!gaveUpNotified) {
                    gaveUpNotified = true
                    EventLog.add("✖ $MAX_ATTEMPTS échecs consécutifs — nouvel essai dans 5 min")
                    notifyEvent("Impossible de rebasculer", "Le système refuse le changement. Nouvel essai dans 5 min.")
                }
                return
            }
            attempts = 0; gaveUpNotified = false
        }
        if (attempts == 0) {
            EventLog.add("⚠ Basculement détecté (${reason ?: "contrôle périodique"}) : data sur " +
                "${Sims.labelFor(this, def)} au lieu de ${Sims.labelFor(this, target)}")
        }

        when (SimSwitcher.state()) {
            SimSwitcher.State.READY -> {
                attempts++
                lastFixAt = now
                try {
                    SimSwitcher.setDefaultDataSub(target)
                    EventLog.add("→ Rebasculement demandé (essai $attempts)")
                    if (!isMobileDataOn(target)) {
                        runCatching { EventLog.add("→ " + SimSwitcher.enableMobileData(target)) }
                            .onFailure { EventLog.add("✖ Activation des données : ${it.javaClass.simpleName} ${it.message ?: ""}") }
                    }
                } catch (t: Throwable) {
                    EventLog.add("✖ Échec du rebasculement : ${t.javaClass.simpleName} ${t.message ?: ""}")
                }
                bg.postDelayed({ doCheck("vérification après correction") }, 2_500)
            }
            else -> {
                if (!shizukuMissingNotified) {
                    shizukuMissingNotified = true
                    EventLog.add("✖ Shizuku non disponible (${SimSwitcher.state()}) — impossible de rebasculer")
                    notifyEvent(
                        "Basculement non corrigé",
                        "La data est passée sur ${Sims.labelFor(this, def)}. Lancez Shizuku pour que l'app puisse corriger."
                    )
                }
            }
        }
        updateOngoing()
    }

    private fun isMobileDataOn(subId: Int): Boolean =
        runCatching { tm.createForSubscriptionId(subId).isDataEnabled }.getOrDefault(true)

    /**
     * Après une correction faite par l'app, vérifie que l'interrupteur « Données mobiles »
     * est bien activé sur la SIM cible, et l'active sinon.
     * Limité à 2 min après une correction : si vous coupez la data vous-même plus tard,
     * l'app ne la rallume pas.
     */
    private fun ensureDataOn(target: Int) {
        if (lastFixAt == 0L || SystemClock.elapsedRealtime() - lastFixAt > 120_000) return
        if (isMobileDataOn(target)) return
        if (SimSwitcher.state() != SimSwitcher.State.READY) return
        try {
            EventLog.add("⚠ Données mobiles coupées sur la SIM cible après le basculement")
            EventLog.add("→ " + SimSwitcher.enableMobileData(target))
        } catch (t: Throwable) {
            EventLog.add("✖ Impossible d'activer les données : ${t.javaClass.simpleName} ${t.message ?: ""}")
            notifyEvent("Données mobiles coupées",
                "La SIM a été rebasculée mais la data est coupée. Activez « Données mobiles » à la main.")
        }
    }

    /** Signale (une fois) quand la SIM réellement utilisée diffère de la SIM par défaut. */
    private fun reportTemporarySwitch(target: Int) {
        val active = Sims.activeDataSubId()
        if (active != SubscriptionManager.INVALID_SUBSCRIPTION_ID && active != target) {
            if (active != lastTempActive) {
                lastTempActive = active
                EventLog.add("ℹ Basculement temporaire géré par le système vers ${Sims.labelFor(this, active)} " +
                    "(appel en cours sur l'autre SIM ou basculement automatique)")
            }
        } else if (lastTempActive != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            lastTempActive = SubscriptionManager.INVALID_SUBSCRIPTION_ID
            EventLog.add("ℹ Fin du basculement temporaire")
        }
    }

    private fun maybeBlockAutoSwitch(subIds: List<Int>) {
        if (autoSwitchApplied || !Prefs.blockAutoSwitch(this) || Build.VERSION.SDK_INT < 34) return
        if (SimSwitcher.state() != SimSwitcher.State.READY || subIds.isEmpty()) return
        autoSwitchApplied = true
        val msg = runCatching { SimSwitcher.disableAutoDataSwitch(subIds) }
            .getOrElse { "Basculement auto : ${it.javaClass.simpleName} ${it.message ?: ""}" }
        EventLog.add(msg)
    }

    // ---------------------------------------------------------------- notifications

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_GUARD, "Surveillance permanente", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_EVENTS, "Basculements détectés", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun ongoingNotification(): Notification =
        NotificationCompat.Builder(this, CH_GUARD)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setContentTitle("Data SIM Guard actif")
            .setContentText("Data verrouillée sur ${Sims.labelFor(this, Prefs.targetSubId(this))}")
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .build()

    private fun updateOngoing() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ONGOING, ongoingNotification())
    }

    private fun notifyEvent(title: String, text: String) {
        val n = NotificationCompat.Builder(this, CH_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_EVENT, n) }
    }
}
