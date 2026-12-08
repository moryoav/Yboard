package com.yboard.keyboard.local

import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.yboard.keyboard.settings.SecretCipher
import java.security.MessageDigest
import java.security.SecureRandom
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Cloudflare Access OAuth for the private model hostname. */
internal class PersonalGemmaAccess(private val prefs: SharedPreferences) {
    private val cipher = SecretCipher("yboard_personal_gemma_access")
    private val random = SecureRandom()

    val signedIn: Boolean get() = prefs.contains(SESSION)

    fun prepare(client: OkHttpClient): Uri {
        val metadata = jsonRequest(client, Request.Builder().url("$ORIGIN/.well-known/oauth-authorization-server"))
        if (metadata.getString("issuer") != ISSUER) throw SignInProblem("Cloudflare sign-in could not be verified.")
        val authorization = endpoint(metadata.getString("authorization_endpoint"))
        val token = endpoint(metadata.getString("token_endpoint"))
        val clientId = prefs.getString(CLIENT, null) ?: register(client, endpoint(metadata.getString("registration_endpoint")))
        val state = nonce()
        val verifier = nonce()
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        save(PENDING, JSONObject().put("state", state).put("verifier", verifier)
            .put("token", token.toString()).put("client", clientId).put("expires", System.currentTimeMillis() + 15 * 60_000L))
        val url = authorization.newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("resource", ORIGIN)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .build()
        return Uri.parse(url.toString())
    }

    fun finish(client: OkHttpClient, link: Uri) {
        val pending = load(PENDING) ?: throw SignInProblem("Open Personal Gemma and start sign-in again.")
        val state = link.getQueryParameters("state").singleOrNull().orEmpty()
        if (!MessageDigest.isEqual(state.toByteArray(), pending.getString("state").toByteArray()) ||
            pending.getLong("expires") <= System.currentTimeMillis()
        ) throw SignInProblem("This sign-in request expired or does not match. Start again in Yboard.")
        check(prefs.edit().remove(PENDING).commit())
        if (link.getQueryParameter("error") != null) throw SignInProblem("Cloudflare sign-in was declined or canceled.")
        val code = link.getQueryParameters("code").singleOrNull()?.takeIf { it.length in 1..2048 }
            ?: throw SignInProblem("Cloudflare did not return a sign-in code. Try again.")
        val session = tokenRequest(client, pending,
            FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
                .add("redirect_uri", REDIRECT).add("code_verifier", pending.getString("verifier")))
        save(SESSION, session)
    }

    fun accessToken(client: OkHttpClient, refresh: Boolean = false): String {
        val session = load(SESSION) ?: throw signInRequired()
        if (!refresh && session.getLong("expires") > System.currentTimeMillis() + 30_000L) return session.getString("access")
        val renewed = tokenRequest(client, session, FormBody.Builder().add("grant_type", "refresh_token")
            .add("refresh_token", session.getString("refresh")))
        save(SESSION, renewed)
        return renewed.getString("access")
    }

    fun signInRequired(): SignInProblem {
        clear()
        return SignInProblem("Your Cloudflare sign-in expired. Sign in with email again.")
    }

    fun clear() {
        check(prefs.edit().remove(SESSION).remove(PENDING).commit())
    }

    private fun register(client: OkHttpClient, registration: HttpUrl): String {
        val metadata = JSONObject().put("client_name", "Yboard Android")
            .put("redirect_uris", JSONArray().put(REDIRECT))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
        val result = jsonRequest(client, Request.Builder().url(registration)
            .post(metadata.toString().toRequestBody("application/json".toMediaType())))
        val clientId = result.getString("client_id")
        check(clientId.isNotBlank() && clientId.length <= 512)
        check(prefs.edit().putString(CLIENT, clientId).commit())
        return clientId
    }

    private fun tokenRequest(client: OkHttpClient, current: JSONObject, body: FormBody.Builder): JSONObject {
        val clientId = current.getString("client")
        val token = endpoint(current.getString("token"))
        val request = Request.Builder().url(token).post(body.add("client_id", clientId).add("resource", ORIGIN).build())
        val result = jsonRequest(client, request)
        val access = result.getString("access_token")
        val refresh = result.optString("refresh_token", current.optString("refresh"))
        val seconds = result.getLong("expires_in")
        check(result.getString("token_type").equals("Bearer", ignoreCase = true))
        check(access.isNotBlank() && access.length <= 4096 && access.none(Char::isWhitespace))
        check(refresh.isNotBlank() && refresh.length <= 4096 && refresh.none(Char::isWhitespace))
        check(seconds in 1..3600)
        return JSONObject().put("client", clientId).put("token", token.toString()).put("access", access)
            .put("refresh", refresh).put("expires", System.currentTimeMillis() + seconds * 1000)
    }

    private fun jsonRequest(client: OkHttpClient, request: Request.Builder): JSONObject {
        client.newCall(request.header("Accept", "application/json").build()).execute().use { response ->
            val source = response.body?.source() ?: throw SignInProblem("Cloudflare returned an empty sign-in response.")
            if (source.request(16_385L)) throw SignInProblem("Cloudflare returned an invalid sign-in response.")
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(source.readUtf8()).optString("error") }.getOrNull()
                if (error == "invalid_client") prefs.edit().remove(CLIENT).apply()
                if (error == "invalid_grant" || error == "invalid_client") throw signInRequired()
                throw SignInProblem("Cloudflare sign-in is unavailable. Try again shortly.")
            }
            return JSONObject(source.readUtf8())
        }
    }

    private fun endpoint(value: String): HttpUrl = value.toHttpUrlOrNull()
        ?.takeIf { it.isHttps && it.host == TEAM && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }
        ?: throw SignInProblem("Cloudflare sign-in could not be verified.")

    private fun save(name: String, json: JSONObject) {
        check(prefs.edit().putString(name, cipher.encrypt(json.toString())).commit())
    }

    private fun load(name: String): JSONObject? = prefs.getString(name, null)?.let { blob ->
        runCatching { JSONObject(cipher.decrypt(blob)) }.getOrNull()
    }

    private fun nonce(): String = base64Url(ByteArray(32).also(random::nextBytes))
    private fun base64Url(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    class SignInProblem(message: String) : Exception(message)

    companion object {
        private const val ORIGIN = "https://yboard-model.yoavmor.com"
        private const val TEAM = "moryoav.cloudflareaccess.com"
        private const val ISSUER = "https://$TEAM"
        private const val REDIRECT = "https://yboard.yoavmor.com/personal-gemma/authorized"
        const val MODEL_URL = "$ORIGIN/personal-model/v1/"
        private const val SESSION = "cloudflare_session"
        private const val PENDING = "cloudflare_pending"
        private const val CLIENT = "cloudflare_client"

        fun isRedirect(uri: Uri): Boolean = uri.scheme == "https" && uri.encodedAuthority == "yboard.yoavmor.com" &&
            uri.encodedPath == "/personal-gemma/authorized"
    }
}
