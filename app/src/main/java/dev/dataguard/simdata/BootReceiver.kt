package dev.dataguard.simdata

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.enabled(context)) {
            EventLog.add("Redémarrage auto de la surveillance (${intent.action?.substringAfterLast('.')})")
            DataGuardService.start(context)
        }
    }
}
