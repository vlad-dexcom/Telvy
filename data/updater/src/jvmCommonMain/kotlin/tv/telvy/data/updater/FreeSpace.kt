package tv.telvy.data.updater

import okio.Path

/**
 * Bytes available to this app on the volume of [dir] (the storage check before V5). Android: `StatFs`, because
 * `java.nio.file.Files.getFileStore` throws `SecurityException` there.
 */
internal expect fun usableSpace(dir: Path): Long
