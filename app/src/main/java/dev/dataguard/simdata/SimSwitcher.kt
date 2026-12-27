package dev.dataguard.simdata

import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.InvocationTargetException

/**
 * Changement de SIM data via les services système internes, appelés au travers de Shizuku
 * (qui tourne avec l'UID shell → possède MODIFY_PHONE_STATE).
 */
object SimSwitcher {

    enum class State { NOT_RUNNING, NO_PERMISSION, TOO_OLD, READY }

    /** TelephonyManager.MOBILE_DATA_POLICY_AUTO_DATA_SWITCH (Android 14+) */
    private const val POLICY_AUTO_DATA_SWITCH = 3

    fun state(): State = try {
        when {
            !Shizuku.pingBinder() -> State.NOT_RUNNING
            Shizuku.isPreV11() -> State.TOO_OLD
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> State.READY
            else -> State.NO_PERMISSION
        }
    } catch (t: Throwable) {
        State.NOT_RUNNING
    }

    private fun asInterface(serviceName: String, stubClass: String): Any {
        val binder = SystemServiceHelper.getSystemService(serviceName)
            ?: error("Service système '$serviceName' introuvable")
        val stub = Class.forName(stubClass)
        return stub.getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(binder))
            ?: error("asInterface a renvoyé null pour $serviceName")
    }

    private fun call(target: Any, name: String, vararg args: Any): Any? {
        val m = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == args.size
        } ?: throw NoSuchMethodException("$name/${args.size} absent sur cette version d'Android")
        return try {
            m.invoke(target, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    /** Définit la SIM data par défaut (équivalent du réglage « Données mobiles » → SIM X). */
    fun setDefaultDataSub(subId: Int) {
        val isub = asInterface("isub", "com.android.internal.telephony.ISub\$Stub")
        call(isub, "setDefaultDataSubId", subId)
    }

    /**
     * Active les données mobiles sur une SIM (interrupteur « Données mobiles » de cette SIM).
     * Le simple changement de SIM par défaut ne l'active pas : si l'interrupteur était
     * coupé sur la SIM cible, la data se coupe. Les Paramètres Android, eux, font les deux.
     */
    fun enableMobileData(subId: Int): String {
        val tel = asInterface("phone", "com.android.internal.telephony.ITelephony\$Stub")
        val reasonUser = 0 // TelephonyManager.DATA_ENABLED_REASON_USER
        val attempts = listOf<() -> Unit>(
            // Android 13+ : (subId, reason, enable, callingPackage) — Shizuku tourne en UID shell
            { call(tel, "setDataEnabledForReason", subId, reasonUser, true, "com.android.shell") },
            // Android 12
            { call(tel, "setDataEnabledForReason", subId, reasonUser, true) },
            // Android 11
            { call(tel, "setUserDataEnabled", subId, true) },
        )
        var last: Throwable? = null
        for (a in attempts) {
            try { a(); return "Données mobiles activées sur la SIM cible" }
            catch (e: NoSuchMethodException) { last = e }
        }
        throw last ?: IllegalStateException("aucune méthode disponible")
    }

    /**
     * Désactive « Basculer automatiquement les données mobiles » (Android 14+) sur toutes les SIM.
     * Renvoie un message de résultat. Sans effet sur les surcouches constructeur (Samsung, Xiaomi…).
     */
    fun disableAutoDataSwitch(subIds: List<Int>): String {
        val tel = asInterface("phone", "com.android.internal.telephony.ITelephony\$Stub")
        var ok = 0
        val errors = mutableListOf<String>()
        for (id in subIds) {
            try {
                call(tel, "setMobileDataPolicyEnabledStatus", id, POLICY_AUTO_DATA_SWITCH, false)
                ok++
            } catch (t: Throwable) {
                errors += "sub $id: ${t.javaClass.simpleName} ${t.message ?: ""}".trim()
            }
        }
        return if (errors.isEmpty()) "Basculement automatique Android désactivé sur $ok SIM"
        else "Basculement auto : $ok OK, erreurs → ${errors.joinToString("; ")}"
    }
}
