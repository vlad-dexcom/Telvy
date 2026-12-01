package tv.telvy.core.ui

/** Card content description: the non-empty [parts] joined by ", ". */
internal fun describe(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString(", ")

private val PositionalArg = Regex("""%(\d+)\$[ds]""")

/**
 * [this] string-resource template with `%N$s`/`%N$d` replaced by [args], as `stringResource(res, *args)` does, so a
 * template resolved in composition can be formatted later inside `semantics {}`.
 */
internal fun String.withArgs(vararg args: String): String =
    PositionalArg.replace(this) { args[it.groupValues[1].toInt() - 1] }
