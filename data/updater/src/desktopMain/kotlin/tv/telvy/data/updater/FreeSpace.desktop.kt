package tv.telvy.data.updater

import okio.Path

internal actual fun usableSpace(dir: Path): Long = java.nio.file.Files.getFileStore(dir.toNioPath()).usableSpace
