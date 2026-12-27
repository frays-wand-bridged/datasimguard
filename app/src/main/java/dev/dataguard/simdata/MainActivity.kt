package dev.dataguard.simdata

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var shizukuStatus: TextView
    private lateinit var btnShizuku: Button
    private lateinit var simGroup: RadioGroup
    private lateinit var currentData: TextView
    private lateinit var chkBlockAuto: CheckBox
    private lateinit var btnToggle: Button
    private lateinit var btnBattery: Button
    private lateinit var logView: TextView

    private val logListener: () -> Unit = { runOnUiThread { logView.text = EventLog.text(); refreshCurrent() } }
    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }
    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val shizukuDeadListener = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyEdgeToEdgeInsets()

        shizukuStatus = findViewById(R.id.shizukuStatus)
        btnShizuku = findViewById(R.id.btnShizuku)
        simGroup = findViewById(R.id.simGroup)
        currentData = findViewById(R.id.currentData)
        chkBlockAuto = findViewById(R.id.chkBlockAuto)
        btnToggle = findViewById(R.id.btnToggle)
        btnBattery = findViewById(R.id.btnBattery)
        logView = findViewById(R.id.logView)

        requestRuntimePermissions()

        Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        Shizuku.addBinderDeadListener(shizukuDeadListener)

        btnShizuku.setOnClickListener { onShizukuClick() }

        chkBlockAuto.isChecked = Prefs.blockAutoSwitch(this)
        chkBlockAuto.visibility = if (Build.VERSION.SDK_INT >= 34) View.VISIBLE else View.GONE
        chkBlockAuto.setOnCheckedChangeListener { _, checked ->
            Prefs.setBlockAutoSwitch(this, checked)
            DataGuardService.requestCheck(this)
        }

        btnToggle.setOnClickListener {
            if (Prefs.enabled(this)) {
                Prefs.setEnabled(this, false)
                DataGuardService.stop(this)
            } else {
                if (Prefs.targetSubId(this) == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    toast("Choisissez d'abord une SIM"); return@setOnClickListener
                }
                if (SimSwitcher.state() != SimSwitcher.State.READY) {
                    toast("Attention : sans Shizuku, l'app détectera les basculements sans pouvoir les corriger")
                }
                Prefs.setEnabled(this, true)
                DataGuardService.start(this)
            }
            refresh()
        }

        btnBattery.setOnClickListener { requestBatteryExemption() }
        findViewById<Button>(R.id.btnClear).setOnClickListener { EventLog.clear() }
    }

    override fun onResume() {
        super.onResume()
        EventLog.addListener(logListener)
        logView.text = EventLog.text()
        refresh()
    }

    override fun onPause() {
        EventLog.removeListener(logListener)
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        Shizuku.removeBinderDeadListener(shizukuDeadListener)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    // ---------------------------------------------------------------- UI

    private fun refresh() {
        shizukuStatus.text = when (SimSwitcher.state()) {
            SimSwitcher.State.READY -> "✅ Shizuku prêt — correction automatique possible"
            SimSwitcher.State.NO_PERMISSION -> "⚠ Shizuku tourne mais l'app n'est pas autorisée"
            SimSwitcher.State.TOO_OLD -> "⚠ Version de Shizuku trop ancienne (v11+ requise)"
            SimSwitcher.State.NOT_RUNNING -> "❌ Shizuku n'est pas lancé"
        }
        btnShizuku.text = when (SimSwitcher.state()) {
            SimSwitcher.State.NO_PERMISSION -> "Autoriser l'app dans Shizuku"
            SimSwitcher.State.READY -> "Shizuku OK"
            else -> "Ouvrir / installer Shizuku"
        }
        btnShizuku.isEnabled = SimSwitcher.state() != SimSwitcher.State.READY

        buildSimList()
        refreshCurrent()

        btnToggle.text = if (Prefs.enabled(this)) "Arrêter la surveillance" else "Démarrer la surveillance"
        val pm = getSystemService(PowerManager::class.java)
        btnBattery.isEnabled = !pm.isIgnoringBatteryOptimizations(packageName)
        btnBattery.text = if (btnBattery.isEnabled) "Exclure de l'optimisation batterie" else "Batterie : OK"
    }

    private fun buildSimList() {
        simGroup.setOnCheckedChangeListener(null)
        simGroup.removeAllViews()
        val subs = Sims.active(this)
        if (subs.isEmpty()) {
            simGroup.addView(TextView(this).apply {
                text = if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED)
                    "Permission « Téléphone » requise pour lister les SIM" else "Aucune SIM active détectée"
            })
            return
        }
        val target = Prefs.targetSubId(this)
        for (info in subs) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = Sims.label(info)
                tag = info.subscriptionId
            }
            simGroup.addView(rb)
            if (info.subscriptionId == target) rb.isChecked = true
        }
        simGroup.setOnCheckedChangeListener { group, checkedId ->
            val subId = group.findViewById<RadioButton>(checkedId)?.tag as? Int ?: return@setOnCheckedChangeListener
            Prefs.setTargetSubId(this, subId)
            EventLog.add("SIM cible choisie : ${Sims.labelFor(this, subId)}")
            DataGuardService.requestCheck(this)
            refreshCurrent()
        }
    }

    private fun refreshCurrent() {
        val def = Sims.defaultDataSubId()
        val active = Sims.activeDataSubId()
        val extra = if (active != def && active != SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            "\nUtilisée en ce moment : ${Sims.labelFor(this, active)} (temporaire)" else ""
        currentData.text = "SIM data actuelle : ${Sims.labelFor(this, def)}$extra"
    }

    // ---------------------------------------------------------------- actions

    private fun onShizukuClick() {
        when (SimSwitcher.state()) {
            SimSwitcher.State.NO_PERMISSION -> Shizuku.requestPermission(1)
            else -> {
                val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                startActivity(
                    launch ?: Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"))
                )
            }
        }
    }

    private fun requestRuntimePermissions() {
        val wanted = buildList {
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 10)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** Android 15+ affiche l'app sous les barres système : on ajoute leur hauteur en marge. */
    private fun applyEdgeToEdgeInsets() {
        val root = findViewById<View>(R.id.root)
        val base = root.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(base + bars.left, base + bars.top, base + bars.right, base + bars.bottom)
            insets
        }
        // Icônes de la barre d'état en foncé (fond clair)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
