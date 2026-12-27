package dev.dataguard.simdata

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/** Petit journal persistant (200 dernières lignes), affiché dans l'écran principal. */
object EventLog {
    private const val MAX = 200
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE)
    private var file: File? = null

    @Synchronized
    fun init(c: Context) {
        file = File(c.filesDir, "events.log").also { f ->
            if (f.exists()) runCatching { f.readLines().takeLast(MAX).forEach { lines.addLast(it) } }
        }
    }

    fun add(msg: String) {
        Log.i("DataSimGuard", msg)
        synchronized(this) {
            lines.addLast("${fmt.format(Date())}  $msg")
            while (lines.size > MAX) lines.removeFirst()
            runCatching { file?.writeText(lines.joinToString("\n")) }
        }
        listeners.forEach { it() }
    }

    @Synchronized
    fun text(): String = lines.reversed().joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear(); runCatching { file?.delete() }
        listeners.forEach { it() }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
}
