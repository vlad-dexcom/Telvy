package tv.telvy.core.network

import kotlinx.io.IOException
import tv.telvy.core.common.Redactor

/** Thrown for any request (or redirect target) whose scheme is not https; the request never reaches the network. */
public class CleartextRequestException(url: String) : IOException("Cleartext request blocked: ${Redactor.redact(url)}")
