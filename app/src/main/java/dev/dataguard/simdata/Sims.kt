package dev.dataguard.simdata

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager

object Sims {
    @SuppressLint("MissingPermission")
    fun active(c: Context): List<SubscriptionInfo> = try {
        c.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList
            ?.sortedBy { it.simSlotIndex }
            ?: emptyList()
    } catch (e: SecurityException) {
        emptyList()
    }

    fun label(info: SubscriptionInfo): String =
        "SIM ${info.simSlotIndex + 1} — ${info.displayName} (${info.carrierName})"

    fun labelFor(c: Context, subId: Int): String {
        if (subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return "aucune"
        return active(c).firstOrNull { it.subscriptionId == subId }?.let(::label) ?: "subId $subId"
    }

    fun defaultDataSubId(): Int = SubscriptionManager.getDefaultDataSubscriptionId()

    /** SIM réellement utilisée à l'instant (peut différer temporairement : appel, basculement auto). */
    fun activeDataSubId(): Int = SubscriptionManager.getActiveDataSubscriptionId()
}
