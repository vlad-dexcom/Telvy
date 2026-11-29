package tv.telvy.core.security

import tv.telvy.core.common.Redactor
import kotlin.jvm.JvmInline

/** Wrapper for secret strings: toString() is "[REDACTED]", so it cannot leak via logs/string templates. */
@JvmInline
public value class Secret(public val value: String) {
    override fun toString(): String = Redactor.MASK
}
