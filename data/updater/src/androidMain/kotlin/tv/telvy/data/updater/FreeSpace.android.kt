package tv.telvy.data.updater

import android.os.StatFs
import okio.Path

internal actual fun usableSpace(dir: Path): Long = StatFs(dir.toString()).availableBytes
