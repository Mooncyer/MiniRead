package mini.read

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-scoped single-thread executor for durable file mutations (save, create, rename, move,
 * import, delete) so Activity recreation or destruction cannot interrupt atomic writes.
 */
internal object MiniReadExecutors {
    val fileIo: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiniRead-file-io")
    }
    private val activeWrites = AtomicInteger(0)

    val hasActiveWrites: Boolean
        get() = activeWrites.get() > 0

    fun submitWrite(task: () -> Unit) {
        activeWrites.incrementAndGet()
        fileIo.execute {
            try {
                task()
            } finally {
                activeWrites.decrementAndGet()
            }
        }
    }
}
