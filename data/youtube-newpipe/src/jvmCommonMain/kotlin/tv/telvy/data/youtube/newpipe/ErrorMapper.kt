package tv.telvy.data.youtube.newpipe

import org.mozilla.javascript.RhinoException
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.HttpResponseException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.UnsupportedTabException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.Redactor
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.CleartextRequestException
import java.io.IOException

/** No playable stream and no manifest URL; mapped to `Unavailable(Unsupported)`. */
internal class NoPlayableStreamsException : Exception("No playable streams")

/** A channel tab requested by the caller that the channel does not have; mapped to `Unavailable(Unsupported)`. */
internal class MissingChannelTabException(tab: String) : Exception("Channel has no $tab tab")

/** NewPipe / JVM exception → [AppError] (§3.4 table, most specific first). Messages never carry URLs with queries. */
internal object ErrorMapper {
    @Suppress("CyclomaticComplexMethod") // a flat table, most specific type first
    fun map(throwable: Throwable): AppError {
        val chain = generateSequence(throwable) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
        val message = safeMessage(throwable)
        securityCause(chain)?.let { return AppError.Security(safeMessage(it), throwable) }
        return when (throwable) {
            is AgeRestrictedContentException -> unavailable(UnavailableReason.AgeRestricted, message)
            is GeographicRestrictionException, is UnsupportedContentInCountryException ->
                unavailable(UnavailableReason.GeoRestricted, message)
            is PrivateContentException -> unavailable(UnavailableReason.Private, message)
            is PaidContentException, is YoutubeMusicPremiumContentException ->
                unavailable(UnavailableReason.Paid, message)
            is AccountTerminatedException -> unavailable(UnavailableReason.AccountTerminated, message)
            is SignInConfirmNotBotException, is ReCaptchaException -> unavailable(UnavailableReason.BotCheck, message)
            is ContentNotSupportedException, is UnsupportedTabException, is NoPlayableStreamsException,
            is MissingChannelTabException, is UpcomingVideoException,
            -> unavailable(UnavailableReason.Unsupported, message)
            is ContentNotAvailableException -> unavailable(UnavailableReason.NotFound, message)
            is HttpResponseException -> AppError.Http(httpStatus(throwable), message)
            is MalformedPageTokenException -> AppError.Parsing(message, throwable)
            is ExtractionException -> AppError.Parsing(message, throwable)
            is IOException -> AppError.Network(message, throwable)
            else -> AppError.Unknown(message, throwable)
        }
    }

    private fun securityCause(chain: List<Throwable>): Throwable? = chain.firstOrNull {
        it is CleartextRequestException || it is HostNotAllowedException || it is ScriptTimeoutError ||
            (it is RhinoException && it.message.orEmpty().contains("prohibited", ignoreCase = true)) ||
            it is SecurityException
    }

    private fun unavailable(reason: UnavailableReason, message: String) = AppError.Unavailable(reason, message)

    private fun httpStatus(e: HttpResponseException): Int =
        STATUS_REGEX.find(e.message.orEmpty())?.groupValues?.get(1)?.toInt() ?: 0

    /** Redacted message without any URL query string or fragment (they carry signatures, tokens, `ip`). */
    fun safeMessage(throwable: Throwable): String {
        val raw = throwable.message ?: throwable::class.simpleName.orEmpty()
        return Redactor.redact(URL_WITH_QUERY.replace(raw) { it.groupValues[1] + "?[REDACTED]" })
    }

    private const val MAX_CAUSE_DEPTH = 16
    private val STATUS_REGEX = Regex("""\s(\d{3}) - """)
    private val URL_WITH_QUERY = Regex("""((?:https?:)?//[^\s"'?#]+)[?#][^\s"']*""", RegexOption.IGNORE_CASE)
}
