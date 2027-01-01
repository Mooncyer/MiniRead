package mini.read

import android.content.Context
import android.os.Build
import java.io.DataInputStream
import java.util.Locale

internal object Str {
    @Volatile
    private var zhTable: Array<String>? = null

    @Volatile
    private var enTable: Array<String>? = null

    private fun ensureLoaded(context: Context) {
        if (zhTable != null) return
        synchronized(this) {
            if (zhTable != null) return
            DataInputStream(context.assets.open("s.bin")).use { inp ->
                val count = inp.readUnsignedShort()
                zhTable = readTable(inp, count)
                enTable = readTable(inp, count)
            }
        }
    }

    private fun readTable(inp: DataInputStream, count: Int): Array<String> =
        Array(count) {
            val len = inp.readUnsignedShort()
            val bytes = ByteArray(len)
            inp.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }

    fun currentLocale(context: Context): Locale {
        val cfg = context.resources.configuration
        return if (Build.VERSION.SDK_INT >= 24) cfg.locales[0] else @Suppress("DEPRECATION") cfg.locale
    }

    fun get(context: Context, id: Int): String {
        ensureLoaded(context)
        val table = if (currentLocale(context).language.startsWith("en", ignoreCase = true)) enTable!! else zhTable!!
        return table[id]
    }
}

internal fun Context.s(id: Int): String = Str.get(this, id)

internal fun Context.s(id: Int, vararg args: Any?): String =
    String.format(Str.currentLocale(this), Str.get(this, id), *args)
