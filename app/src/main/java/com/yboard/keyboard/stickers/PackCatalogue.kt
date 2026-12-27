package com.yboard.keyboard.stickers

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.yboard.keyboard.text.EmojiSearch
import com.yboard.keyboard.voice.OpenAi
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.Reader
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A pack in the catalogue. Its files are encrypted, and [key] opens them. */
class PackOffer(
    val id: String, val key: String, val title: String, val author: String, val tags: List<String>,
    /** Chosen by the people who run the catalogue. */
    val picked: Boolean,
    val views: Int,
) {
    /** What it can be found by. */
    val words = "$title ${tags.joinToString(" ")}".lowercase().split(' ', '-', '_', '|', '(', ')', ',', '!', '.')

    private var content: PackContent? = null

    /** Loads what is in it, once. */
    @Synchronized
    fun content(context: Context): PackContent = content ?: PackCatalogue.content(context, this).also { content = it }

    val hebrew get() = title.any { it in 'א'..'ת' } || tags.any { it == "hebrew" || it.any { c -> c in 'א'..'ת' } }
}

/** What is in a pack: the number of each sticker and the emoji it stands for. */
class PackContent(val title: String, val author: String, val stickers: List<Pair<Int, String>>)

/** Topics to look through without typing. */
enum class PackTopic(val en: String, val he: String, val query: String = "") {
    PICKS("Picks", "מומלצות"), HEBREW("עברית", "עברית"), POPULAR("Popular", "פופולריות"),
    LOVE("Love", "אהבה", "love"), FUNNY("Funny", "מצחיקות", "funny"), CATS("Cats", "חתולים", "cat"), DOGS("Dogs", "כלבים", "dog"),
    CUTE("Cute", "חמודות", "cute"), MEMES("Memes", "ממים", "meme"), BIRTHDAY("Birthday", "יום הולדת", "birthday"),
}

/**
 * The free catalogue of sticker packs at signalstickers.org, which people made for the messenger Signal. The packs
 * themselves are on Signal's servers. A request names the pack or the sticker, and says nothing about you or your text.
 */
object PackCatalogue {
    private const val LIST = "https://api.signalstickers.org/v1/packs/"
    private const val FILES = "https://cdn-ca.signal.org/stickers"
    private const val MAX_FILE = 2L * 1024 * 1024
    private val packId = Regex("[0-9a-f]{32}")
    private val packKey = Regex("[0-9a-f]{64}")
    /** Packs for adults are marked, but a few were missed. */
    private val adult = Regex(
        "\\b(nsfw|sex|sexy|porno?|nudes?|naked|hentai|18\\+|boobs?|ecchi|erotic\\w*|fetish|bdsm|lewd|xxx|kinky?|dick|penis|pussy|секс|эротика|порно)\\b",
    )
    private var client: OkHttpClient? = null

    /** Keeps what it loaded in the cache, so that looking around again needs no internet. */
    @Synchronized
    private fun client(context: Context): OkHttpClient = client ?: OpenAi.http.newBuilder()
        .cache(Cache(File(context.cacheDir, "sticker_catalogue"), 40L * 1024 * 1024)).build().also { client = it }

    private fun <T> get(context: Context, url: String, rules: CacheControl?, read: (ResponseBody) -> T): T {
        val request = Request.Builder().url(url).apply { rules?.let { cacheControl(it) } }.build()
        return client(context).newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw FileNotFoundException("$url: ${response.code}")
            read(response.body ?: throw IOException("No answer"))
        }
    }

    // ------------------------------------------------------------ the catalogue

    /** All packs that suit a keyboard. About 1.2 MB, loaded at most once a day. Without internet, the last one you had. */
    fun load(context: Context): List<PackOffer> {
        val today = CacheControl.Builder().maxStale(1, TimeUnit.DAYS).build()
        return try {
            get(context, LIST, today) { parse(it.charStream()) }
        } catch (error: IOException) {
            try { get(context, LIST, CacheControl.FORCE_CACHE) { parse(it.charStream()) } } catch (_: IOException) { throw error }
        }
    }

    /** Leaves out packs for adults, and moving ones: Android can't play their format. */
    internal fun parse(input: Reader): List<PackOffer> {
        val json = JsonReader(input)
        val offers = ArrayList<PackOffer>()
        val words = HashMap<String, String>() // the same few tags come thousands of times
        json.beginArray()
        while (json.hasNext()) {
            var id = ""; var key = ""; var title = ""; var author = ""
            var tags = emptyList<String>()
            var views = 0
            var picked = false; var suits = true
            json.eachField { part ->
                when (part) {
                    "meta" -> json.eachField { name ->
                        when (name) {
                            "id" -> id = json.nextString()
                            "key" -> key = json.nextString()
                            "tags" -> tags = buildList {
                                json.beginArray()
                                while (json.hasNext()) json.nextString().lowercase().let { add(words.getOrPut(it) { it }) }
                                json.endArray()
                            }
                            "nsfw", "animated" -> if (json.nextBoolean()) suits = false
                            "editorschoice" -> picked = json.nextBoolean()
                            "totalviews" -> views = json.nextInt()
                            else -> json.skipValue()
                        }
                    }
                    "manifest" -> json.eachField { name ->
                        when (name) {
                            "title" -> title = json.nextString().trim()
                            "author" -> author = json.nextString().trim()
                            else -> json.skipValue()
                        }
                    }
                    else -> json.skipValue()
                }
            }
            // The id becomes the name of a folder, so it has to be one.
            if (suits && packId.matches(id) && packKey.matches(key) && !adult.containsMatchIn("${title.lowercase()} ${tags.joinToString(" ")}"))
                offers.add(PackOffer(id, key, title, author, tags, picked, views))
        }
        return offers.sortedByDescending { it.views }
    }

    private inline fun JsonReader.eachField(field: (String) -> Unit) {
        beginObject()
        while (hasNext()) {
            val name = nextName()
            if (peek() == JsonToken.NULL) nextNull() else field(name)
        }
        endObject()
    }

    fun topic(offers: List<PackOffer>, topic: PackTopic): List<PackOffer> = when (topic) {
        PackTopic.PICKS -> offers.filter { it.picked && "whatsapp" !in it.words } // one campaigns against it
        PackTopic.HEBREW -> offers.filter { it.hebrew }
        PackTopic.POPULAR -> offers
        else -> find(offers, topic.query)
    }

    /** The packs for [query], best first. Nearly all have English tags, so a Hebrew word is looked up in English too. */
    fun find(offers: List<PackOffer>, query: String): List<PackOffer> {
        val searches = (listOf(query.lowercase()) + EmojiSearch.inEnglish(query)).map { it.split(' ').filter(String::isNotEmpty) }.filter { it.isNotEmpty() }
        return offers.mapNotNull { offer -> offer.rank(searches)?.let { it to offer } }.sortedBy { it.first }.map { it.second }
    }

    /** The lower, the better. Null when it doesn't have all words of one of the [searches], which come best first. */
    private fun PackOffer.rank(searches: List<List<String>>): Int? {
        searches.forEachIndexed { i, search ->
            val ranks = search.map { word ->
                when {
                    word in words -> 0
                    words.any { it.startsWith(word) } -> 1
                    word.length > 2 && word in author.lowercase() -> 2
                    else -> null
                }
            }
            if (null !in ranks) return i * 10 + ranks.sumOf { it ?: 0 }
        }
        return null
    }

    // ------------------------------------------------------------------- packs

    fun content(context: Context, offer: PackOffer): PackContent = readContent(file(context, offer, "manifest.proto"))

    fun sticker(context: Context, offer: PackOffer, number: Int): ByteArray = file(context, offer, "full/$number")

    private fun file(context: Context, offer: PackOffer, name: String): ByteArray =
        open(get(context, "$FILES/${offer.id}/$name", null) { body ->
            val source = body.source()
            if (source.request(MAX_FILE + 1)) throw IOException("Too large")
            source.readByteArray()
        }, offer.key)

    /** Puts a pack on this phone, complete or not at all. Takes a few seconds. */
    fun add(context: Context, offer: PackOffer) {
        val content = offer.content(context)
        val loaders = Executors.newFixedThreadPool(6)
        val stickers = try {
            loaders.invokeAll(content.stickers.map { (number, emoji) ->
                Callable {
                    val picture = try { sticker(context, offer, number) } catch (_: FileNotFoundException) { null }
                    picture?.let(StickerCodec::fit)?.let { it to emoji }
                }
            }).mapNotNull { it.get() }
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            loaders.shutdownNow()
        }
        if (stickers.isEmpty()) throw IOException("No stickers")
        StickerStore.addPack(context, offer.id, content.title.ifBlank { offer.title }, content.author, stickers)
    }

    /** Opens a file of Signal: 16 bytes to start from, the content in AES, and a checksum over both. */
    internal fun open(file: ByteArray, key: String): ByteArray {
        val end = file.size - 32
        if (end <= 16) throw IOException("Not a sticker file")
        val keys = keysFrom(key.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val checksum = hmac(keys.copyOfRange(32, 64), file.copyOf(end))
        if (!MessageDigest.isEqual(checksum, file.copyOfRange(end, file.size))) throw IOException("Damaged sticker file")
        return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(keys, 0, 32, "AES"), IvParameterSpec(file, 0, 16))
            doFinal(file, 16, end - 16)
        }
    }

    /** The key for AES and the one for the checksum, made from the pack's key with HKDF. */
    private fun keysFrom(key: ByteArray): ByteArray {
        val secret = hmac(ByteArray(32), key)
        val name = "Sticker Pack".toByteArray()
        val first = hmac(secret, name + 1)
        return first + hmac(secret, first + name + 2)
    }

    private fun hmac(key: ByteArray, content: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(content) }

    internal fun readContent(message: ByteArray): PackContent {
        var title = ""
        var author = ""
        val stickers = ArrayList<Pair<Int, String>>()
        fields(message) { number, _, text ->
            when (number) {
                1 -> title = text?.decodeToString().orEmpty().trim()
                2 -> author = text?.decodeToString().orEmpty().trim()
                4 -> {
                    var id = 0
                    var emoji = ""
                    fields(text ?: return@fields) { part, value, name ->
                        if (part == 1) id = value.toInt() else if (part == 2) emoji = name?.decodeToString().orEmpty()
                    }
                    stickers.add(id to emoji)
                }
            }
        }
        return PackContent(title, author, stickers)
    }

    /** Goes through a protobuf message. Texts and messages inside it come as bytes, everything else as a number. */
    private fun fields(message: ByteArray, field: (number: Int, value: Long, bytes: ByteArray?) -> Unit) {
        var at = 0
        fun number(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (at >= message.size || shift > 63) throw IOException("Damaged pack")
                val byte = message[at++].toInt()
                value = value or ((byte and 127).toLong() shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }
        while (at < message.size) {
            val tag = number().toInt()
            when (tag and 7) {
                0 -> field(tag ushr 3, number(), null)
                2 -> {
                    val size = number()
                    if (size < 0 || size > message.size - at) throw IOException("Damaged pack")
                    val start = at
                    at += size.toInt()
                    field(tag ushr 3, 0, message.copyOfRange(start, at))
                }
                else -> throw IOException("Damaged pack")
            }
        }
    }
}
