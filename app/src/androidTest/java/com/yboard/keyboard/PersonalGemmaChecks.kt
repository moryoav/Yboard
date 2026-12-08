package com.yboard.keyboard

import android.app.Instrumentation
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.yboard.keyboard.local.LocalQwen
import com.yboard.keyboard.local.PersonalGemma
import com.yboard.keyboard.local.PersonalGemmaAccess
import com.yboard.keyboard.local.QwenModel
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** The fixture contains fixed synthetic adapter weights and never contacts the download server. */
internal object PersonalGemmaChecks {
    fun checkSignIn(test: Instrumentation): String {
        val prefs = test.targetContext.getSharedPreferences("cloudflare_sign_in_fixture", Context.MODE_PRIVATE)
        val issuer = "https://moryoav.cloudflareaccess.com"
        val redirect = "https://yboard.yoavmor.com/personal-gemma/authorized"
        var exchanges = 0
        var challenge = ""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.pathSegments.last()) {
                "oauth-authorization-server" -> """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize",
                    "token_endpoint":"$issuer/token","registration_endpoint":"$issuer/register"}"""
                "register" -> """{"client_id":"test-android-client"}"""
                "token" -> {
                    val form = request.body as FormBody
                    val params = (0 until form.size).associate { form.name(it) to form.value(it) }
                    check(params["client_id"] == "test-android-client")
                    check(params["resource"] == "https://yboard-model.yoavmor.com")
                    if (exchanges++ == 0) {
                        check(params["grant_type"] == "authorization_code" && params["redirect_uri"] == redirect)
                        val verifier = checkNotNull(params["code_verifier"])
                        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
                        check(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest) == challenge)
                    } else {
                        check(params["grant_type"] == "refresh_token" && params["refresh_token"] == "fixture-refresh-1")
                    }
                    """{"token_type":"Bearer","access_token":"fixture-access-$exchanges",
                        "refresh_token":"fixture-refresh-$exchanges","expires_in":900}"""
                }
                else -> error("Unexpected fixture endpoint")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("Cloudflare fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            val url = PersonalGemmaAccess(prefs).prepare(client)
            val state = checkNotNull(url.getQueryParameter("state"))
            challenge = checkNotNull(url.getQueryParameter("code_challenge"))
            check(url.getQueryParameter("code_challenge_method") == "S256")
            fun callback(state: String) = Uri.parse(redirect).buildUpon()
                .appendQueryParameter("code", "fixture-code").appendQueryParameter("state", state).build()
            val resumed = PersonalGemmaAccess(prefs)
            check(runCatching { resumed.finish(client, callback("wrong-state")) }.isFailure && exchanges == 0)
            resumed.finish(client, callback(state))
            check(runCatching { resumed.finish(client, callback(state)) }.isFailure && exchanges == 1)
            check(resumed.accessToken(client) == "fixture-access-1")
            check(resumed.accessToken(client, refresh = true) == "fixture-access-2")
            check(prefs.all.values.none { "fixture-refresh-" in it.toString() })
            check(PersonalGemmaAccess(prefs).accessToken(client) == "fixture-access-2")
            resumed.clear()
            check(!PersonalGemmaAccess(prefs).signedIn)
            return "Verified PKCE, callback state and replay checks, encrypted persistence, refresh and sign-out"
        } finally {
            prefs.edit().clear().commit()
        }
    }

    fun run(test: Instrumentation, reopen: Boolean): String {
        val base = QwenModel.Variant.GEMMA
        test.runOnMainSync {
            QwenModel.init(test.targetContext)
            PersonalGemma.init(test.targetContext)
        }
        val fixtures = test.targetContext.getExternalFilesDir(null)
        if (!reopen && !QwenModel.state.value[base].ready) {
            QwenModel.importVerified(File(fixtures, "fixture-gemma-base.gguf"), base)
        }
        check(QwenModel.state.value[base].ready)
        if (reopen) {
            check(PersonalGemma.activeDigest(QwenModel.selected) != null) { "Personal Gemma did not restore after restart" }
            check(LocalQwen.predictBlocking("I will be").words.isNotEmpty())
            test.runOnMainSync { PersonalGemma.setEnabled(false) }
            return "Personal Gemma selection and verified download restored after restart"
        }
        val payload = File(fixtures, "synthetic-personal.gguf").readBytes()
        val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it.toInt() and 255) }
        val key = "S".repeat(43)
        fun service(expectedHash: String) = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == "yboard.yoavmor.com")
            check(request.header("Authorization") == "Bearer $key")
            val body = if (request.url.encodedPath.endsWith("manifest.json")) {
                JSONObject().put("schemaVersion", 1).put("baseSha256", base.sha256)
                    .put("sha256", expectedHash).put("bytes", payload.size)
                    .put("createdAt", "2026-12-08T00:00:00Z").toString().toResponseBody()
            } else {
                check(request.url.encodedPath.endsWith("$expectedHash.gguf"))
                payload.toResponseBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Synthetic fixture").body(body).build()
        }.build()

        test.runOnMainSync {
            QwenModel.acceptGemmaTerms()
            QwenModel.select(base)
            PersonalGemma.setEnabled(false)
            check(PersonalGemma.setKey(key))
        }
        val sentence = "I will be"
        val words = listOf("there", "three", "the")
        val baseScores = QwenChecks.rank(sentence, words)
        val fixtureService = service(sha)
        test.runOnMainSync { PersonalGemma.download(fixtureService) }
        awaitDownload()
        check(PersonalGemma.state.value.installed?.sha256 == sha) { PersonalGemma.state.value.error.orEmpty() }
        test.runOnMainSync { PersonalGemma.setEnabled(true) }
        val scores = QwenChecks.rank(sentence, words)
        check(scores.all(Double::isFinite) && !scores.contentEquals(baseScores)) { "The adapter did not change scores" }
        val corrupted = service("0".repeat(64))
        test.runOnMainSync { PersonalGemma.download(corrupted) }
        awaitDownload()
        check(PersonalGemma.state.value.error?.contains("verification") == true)
        check(PersonalGemma.activeDigest(QwenModel.selected) == sha)
        check(QwenChecks.rank(sentence, words).contentEquals(scores)) { "Failed update replaced the active adapter" }
        return "Authenticated fixture download, verification, score changes and rejected update passed"
    }

    private fun awaitDownload() {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (PersonalGemma.state.value.busy && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        check(!PersonalGemma.state.value.busy) { "Fixture download timed out" }
    }
}
