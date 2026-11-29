@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Session artwork loader on the media transport (spec §3.5/§3.6): every request goes through [StreamDataSource], so
 * artwork is https-only, redirect-checked and gets no item headers (artwork host ≠ stream host).
 */
internal class StreamBitmapLoader(
    private val dataSources: StreamDataSource.Factory,
    private val executor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor()),
) : BitmapLoader, AutoCloseable {
    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = executor.submit<Bitmap> { decode(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = executor.submit<Bitmap> {
        val source = dataSources.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(uri).setLength(MAX_ARTWORK_BYTES.toLong()).build())
            decode(DataSourceUtil.readToEnd(source))
        } finally {
            source.close()
        }
    }

    override fun close() {
        executor.shutdown()
    }

    private fun decode(data: ByteArray): Bitmap =
        BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Undecodable artwork")

    private companion object {
        const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
    }
}
