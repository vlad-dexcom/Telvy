package tv.telvy

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.feature.settings.FileResult
import tv.telvy.feature.settings.SafBackupFileGateway
import java.io.File
import java.io.FileNotFoundException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** settings-feature AC-36 (and AC-30, AC-34 on Android): the SAF gateway. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SafBackupFileGatewayTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val document: Uri = Uri.parse("content://$AUTHORITY/document/backup")

    @BeforeTest
    fun setUp() {
        RecordingDocuments.reset(File(context.cacheDir, "doc.bin"))
        Robolectric.setupContentProvider(RecordingDocuments::class.java, AUTHORITY)
    }

    /** Launches the given contract and answers with [uri] (null = the user cancelled). */
    private class TestRegistry(private val uri: () -> Uri?) : ActivityResultRegistry() {
        val launched = mutableListOf<Intent>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launched += contract.createIntent(RuntimeEnvironment.getApplication(), input)
            val answer = uri()
            dispatchResult(requestCode, Activity.RESULT_OK, answer?.let { Intent().setData(it) })
        }
    }

    @Test
    fun ac36LaunchesCreateDocumentAndWritesWithTruncate() = runTest {
        val gateway = SafBackupFileGateway(context)
        val registry = TestRegistry { document }
        gateway.register(registry)
        assertEquals(FileResult.Written, gateway.save("sealed".encodeToByteArray()))
        val intent = registry.launched.single()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("application/octet-stream", intent.type)
        assertTrue(
            intent.getStringExtra(
                Intent.EXTRA_TITLE
            )!!.matches(Regex("telvy-settings-\\d{4}-\\d{2}-\\d{2}\\.telvy-settings"))
        )
        assertEquals(listOf("wt"), RecordingDocuments.modes)
        assertContentEquals("sealed".encodeToByteArray(), RecordingDocuments.file.readBytes())
    }

    @Test
    fun ac36LaunchesOpenDocumentAndReadsAtMostMaxPlusOne() = runTest {
        RecordingDocuments.file.writeBytes(ByteArray(500) { 7 })
        val gateway = SafBackupFileGateway(context)
        val registry = TestRegistry { document }
        gateway.register(registry)
        val read = assertIs<FileResult.Read>(gateway.open(100))
        assertEquals(101, read.bytes.size)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, registry.launched.single().action)
        assertEquals(listOf("r"), RecordingDocuments.modes)
    }

    @Test
    fun ac36CancelledPickerAndUnregisteredGateway() = runTest {
        val gateway = SafBackupFileGateway(context)
        assertEquals(FileResult.Failed, gateway.save(ByteArray(1)), "no launcher registered")
        val registration = gateway.register(TestRegistry { null })
        assertNull(gateway.save(ByteArray(1)))
        assertNull(gateway.open(10))
        registration.close()
        assertEquals(FileResult.Failed, gateway.open(10))
    }

    /** AC-34: a failed write deletes the incomplete document best effort and reports Failed. */
    @Test
    fun ac34FailedWriteDeletesTheDocument() = runTest {
        RecordingDocuments.failOpen = true
        val gateway = SafBackupFileGateway(context)
        gateway.register(TestRegistry { document })
        assertEquals(FileResult.Failed, gateway.save("x".encodeToByteArray()))
        assertEquals(listOf("android:deleteDocument"), RecordingDocuments.deletes)
    }

    @Test
    fun ac35AvailableOnlyWhenBothPickersResolve() {
        // `available` is resolved once per gateway, so each check uses a new one.
        assertFalse(SafBackupFileGateway(context).available)
        val packageManager = shadowOf(context.packageManager)
        listOf(Intent.ACTION_CREATE_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT).forEach { action ->
            val type = if (action == Intent.ACTION_CREATE_DOCUMENT) "application/octet-stream" else "*/*"
            val component = ComponentName("com.android.documentsui", "Picker$action")
            packageManager.addActivityIfNotPresent(component)
            packageManager.addIntentFilterForActivity(
                component,
                IntentFilter(action).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType(type)
                },
            )
            if (action == Intent.ACTION_CREATE_DOCUMENT) assertFalse(SafBackupFileGateway(context).available)
        }
        assertTrue(SafBackupFileGateway(context).available)
    }

    /** A document provider stand-in that records open modes and delete calls. */
    class RecordingDocuments : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            if (failOpen) throw FileNotFoundException("refused")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            deletes += method
            return Bundle()
        }

        override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null

        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0

        companion object {
            lateinit var file: File
            val modes = mutableListOf<String>()
            val deletes = mutableListOf<String>()
            var failOpen = false

            fun reset(target: File) {
                file = target.also { it.writeBytes(ByteArray(0)) }
                modes.clear()
                deletes.clear()
                failOpen = false
            }
        }
    }

    private companion object {
        const val AUTHORITY = "tv.telvy.test.documents"
    }
}
