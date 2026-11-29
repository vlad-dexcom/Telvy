package tv.telvy.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.appResultOf
import tv.telvy.core.common.flatMap
import tv.telvy.core.security.Secret

public data class AccountProfile(
    /** Stable Google-side identifier (e.g. channel ID / obfuscated gaia ID from accounts_list). */
    val externalId: String,
    val displayName: String,
    val email: String?,
    val avatarUrl: String?,
)

public fun interface AccountProfileSource {
    public suspend fun fetch(accessToken: Secret): AppResult<AccountProfile>
}

/**
 * POST https://www.youtube.com/youtubei/v1/account/accounts_list with the TV client context, via a GoogleAuth client.
 */
public class InnerTubeAccountProfileSource(private val googleApiClient: HttpClient) : AccountProfileSource {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetch(accessToken: Secret): AppResult<AccountProfile> = appResultOf(
        mapError = { AppError.Network("accounts_list request failed", it) },
    ) {
        val response = googleApiClient.post(ACCOUNTS_LIST_URL) {
            attributes.put(ExplicitBearer, accessToken)
            contentType(ContentType.Application.Json)
            setBody(requestBody.toString())
        }
        response.status.value to if (response.status.isSuccess()) response.bodyAsText() else null
    }.flatMap { (status, body) ->
        if (body == null) {
            AppResult.Failure(AppError.Http(status, "accounts_list failed"))
        } else {
            parseProfile(body)?.let { AppResult.Success(it) }
                ?: AppResult.Failure(AppError.Unknown("Unexpected accounts_list response"))
        }
    }

    @Suppress("ReturnCount") // Guard clauses over an untrusted, loosely structured response.
    internal fun parseProfile(body: String): AccountProfile? {
        val root = try {
            json.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val items = mutableListOf<JsonObject>()
        collectObjects(root, "accountItem", items)
        val item = items.firstOrNull { (it["isSelected"] as? JsonPrimitive)?.content == "true" } ?: items.firstOrNull()
            ?: return null
        val externalId = (findString(item, "datasyncIdToken") ?: findString(item, "clientCacheKey"))
            ?.substringBefore("||")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return AccountProfile(
            externalId = externalId,
            displayName = text(item["accountName"]).orEmpty(),
            email = text(item["accountByline"])?.takeIf { '@' in it },
            avatarUrl = avatarUrl(item),
        )
    }

    private fun avatarUrl(item: JsonObject): String? {
        val thumbnails = (item["accountPhoto"] as? JsonObject)?.get("thumbnails") as? JsonArray
        val url = thumbnails?.mapNotNull { (it as? JsonObject)?.string("url") }?.lastOrNull()
        val absolute = if (url?.startsWith("//") == true) "https:$url" else url
        return absolute?.takeIf { it.startsWith("https://") }
    }

    private fun text(element: JsonElement?): String? {
        val obj = element as? JsonObject
        val runs = (obj?.get("runs") as? JsonArray)
            ?.joinToString("") { (it as? JsonObject)?.string("text").orEmpty() }
            ?.takeIf { it.isNotEmpty() }
        return obj?.string("simpleText") ?: runs
    }

    private fun collectObjects(element: JsonElement, key: String, into: MutableList<JsonObject>) {
        when (element) {
            is JsonObject -> element.forEach { (name, value) ->
                if (name == key && value is JsonObject) into += value
                collectObjects(value, key, into)
            }
            is JsonArray -> element.forEach { collectObjects(it, key, into) }
            is JsonPrimitive -> Unit
        }
    }

    private fun findString(element: JsonElement, key: String): String? = when (element) {
        is JsonObject -> (element[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: element.values.firstNotNullOfOrNull { findString(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findString(it, key) }
        is JsonPrimitive -> null
    }

    private companion object {
        const val ACCOUNTS_LIST_URL = "https://www.youtube.com/youtubei/v1/account/accounts_list?prettyPrint=false"

        val requestBody = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "TVHTML5")
                    put("clientVersion", "7.20250101.00.00")
                    put("hl", "en")
                }
            }
            put("callCircumstance", "SWITCHING_USERS_FULL")
        }
    }
}
