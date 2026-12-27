package dev.dataguard.simdata

import android.content.Context
import android.telephony.SubscriptionManager

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("dataguard", Context.MODE_PRIVATE)

    fun targetSubId(c: Context): Int =
        sp(c).getInt("target_sub", SubscriptionManager.INVALID_SUBSCRIPTION_ID)

    fun setTargetSubId(c: Context, subId: Int) = sp(c).edit().putInt("target_sub", subId).apply()

    fun enabled(c: Context): Boolean = sp(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()

    fun blockAutoSwitch(c: Context): Boolean = sp(c).getBoolean("block_auto", true)
    fun setBlockAutoSwitch(c: Context, v: Boolean) = sp(c).edit().putBoolean("block_auto", v).apply()
}
