package tv.telvy.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import java.io.InputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android [BackupFileGateway] (§3.7): Storage Access Framework only (`ACTION_CREATE_DOCUMENT` /
 * `ACTION_OPEN_DOCUMENT`), no storage permission, no `FileProvider`, no persisted URI permission. The pickers are
 * registered on the screen's [ActivityResultRegistry] while Settings is shown ([register]). URIs never reach logs.
 */
public class SafBackupFileGateway internal constructor(
    private val context: Context,
    private val io: CoroutineDispatcher,
    private val today: () -> LocalDate,
) : BackupFileGateway {
    @Suppress("InjectDispatcher") // Fixed public constructor; tests use the internal one.
    public constructor(context: Context) : this(context.applicationContext, Dispatchers.IO, LocalDate::now)

    private var createLauncher: ActivityResultLauncher<String>? = null
    private var openLauncher: ActivityResultLauncher<Array<String>>? = null
    private var pending: CompletableDeferred<Uri?>? = null

    /** Resolved once per gateway (two PackageManager queries), not on every UI state emission. */
    override val available: Boolean by lazy {
        resolves(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(MIME)) &&
            resolves(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"))
    }

    /** Registers the two SAF contracts on [registry]; closing unregisters them (the screen left). */
    public fun register(registry: ActivityResultRegistry): AutoCloseable {
        val id = Registrations.incrementAndGet()
        val create = registry.register("telvy_settings_create_$id", ActivityResultContracts.CreateDocument(MIME)) {
            pending?.complete(it)
        }
        val open = registry.register("telvy_settings_open_$id", ActivityResultContracts.OpenDocument()) {
            pending?.complete(it)
        }
        createLauncher = create
        openLauncher = open
        return AutoCloseable {
            create.unregister()
            open.unregister()
            if (createLauncher === create) createLauncher = null
            if (openLauncher === open) openLauncher = null
            pending?.complete(null)
        }
    }

    @Suppress("ReturnCount")
    override suspend fun save(bytes: ByteArray): FileResult? {
        val launcher = createLauncher ?: return FileResult.Failed
        val uri = pick { launcher.launch("telvy-settings-${today()}.telvy-settings") } ?: return null
        return withContext(io) { write(uri, bytes) }
    }

    @Suppress("ReturnCount")
    override suspend fun open(maxBytes: Int): FileResult? {
        val launcher = openLauncher ?: return FileResult.Failed
        val uri = pick { launcher.launch(arrayOf("*/*")) } ?: return null
        return withContext(io) { read(uri, maxBytes) }
    }

    @Suppress("RedundantSuspendModifier") // Awaits the picker result.
    private suspend fun pick(launch: () -> Unit): Uri? {
        val result = CompletableDeferred<Uri?>()
        pending = result
        return try {
            launch()
            result.await()
        } finally {
            if (pending === result) pending = null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun write(uri: Uri, bytes: ByteArray): FileResult {
        val resolver = context.contentResolver
        return try {
            val stream = resolver.openOutputStream(uri, "wt") ?: return failed("write", null)
            stream.use { it.write(bytes) }
            FileResult.Written
        } catch (e: CancellationException) {
            deleteQuietly(uri)
            throw e
        } catch (e: Exception) {
            // An incomplete export is deleted best effort; a failed delete is still reported as a failure (AC-34).
            deleteQuietly(uri)
            failed("write", e)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun read(uri: Uri, maxBytes: Int): FileResult = try {
        context.contentResolver.openInputStream(uri)?.use { FileResult.Read(it.readAtMost(maxBytes + 1)) }
            ?: failed("read", null)
    } catch (e: Exception) {
        failed("read", e)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun deleteQuietly(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            Log.w(Tag) { "delete of incomplete export failed: ${e::class.simpleName}" }
        }
    }

    private fun failed(operation: String, e: Exception?): FileResult {
        Log.w(Tag) { "$operation failed: ${e?.let { it::class.simpleName } ?: "no stream"}" }
        return FileResult.Failed
    }

    private fun resolves(intent: Intent): Boolean =
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null

    private companion object {
        const val MIME = "application/octet-stream"
        const val Tag = "SettingsFiles"
        val Registrations = AtomicInteger()
    }
}

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
private fun InputStream.readAtMost(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var total = 0
    while (total < limit) {
        val n = read(buffer, total, limit - total)
        if (n < 0) break
        total += n
    }
    return buffer.copyOf(total)
}
