package com.yboard.keyboard.text

import android.content.Context
import com.yboard.keyboard.settings.replaceTexts
import com.yboard.keyboard.settings.texts
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Where your finger really goes when it swipes to a letter, as an offset from the middle of the key in key widths.
 * Learned from words you kept. The first letter is left out: the finger starts there on purpose.
 * Holds one running average per letter, never a path or a word.
 */
internal class FingerMap(saved: String? = null, private val save: (String) -> Unit = {}) {
    private class Habit(var uses: Float, var x: Float, var y: Float)

    private val habits = HashMap<Char, Habit>()

    init { load(saved) }

    /** Takes over a [snapshot] in place of everything learned so far. */
    fun load(saved: String?) {
        habits.clear()
        saved.orEmpty().split('|').forEach { entry ->
            val parts = entry.split(' ')
            val numbers = parts.drop(1).mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
            if (parts[0].length == 1 && numbers.size == 3 && numbers[0] > 0f)
                habits[parts[0][0]] = Habit(numbers[0].coerceAtMost(MEMORY), numbers[1], numbers[2])
        }
    }

    /** Learns from the [path] that was kept as [word]. [keys] and [path] are in pixels. */
    fun learn(word: String, path: List<Pt>, keys: Map<Char, Pt>, keyWidth: Float) {
        val letters = ArrayList<Char>()
        for (letter in word.lowercase()) if (letter.isLetter() && letter in keys && letters.lastOrNull() != letter) letters.add(letter)
        if (letters.size < 2 || !(keyWidth > 0f)) return
        val line = dense(path.filter { it.x.isFinite() && it.y.isFinite() }.map { Pt(it.x / keyWidth, it.y / keyWidth) })
        if (line.size < letters.size) return
        val centers = letters.map { letter -> keys.getValue(letter).let { Pt(it.x / keyWidth, it.y / keyWidth) } }
        val points = align(centers, line)
        // A letter the path never came near says the word was wrong, not where the finger goes.
        if (points.indices.any { hypot(line[points[it]].x - centers[it].x, line[points[it]].y - centers[it].y) > FAR }) return
        for (i in 1 until letters.size) {
            val point = line[points[i]]
            val habit = habits.getOrPut(letters[i]) { Habit(0f, 0f, 0f) }
            habit.uses = minOf(habit.uses + 1f, MEMORY)
            habit.x += (point.x - centers[i].x - habit.x) / habit.uses
            habit.y += (point.y - centers[i].y - habit.y) / habit.uses
        }
        save(snapshot())
    }

    /**
     * The offset for every letter in [keys]. A letter with few examples follows the others: their average, and how
     * it changes from the left to the right edge. With few examples altogether everything stays close to zero.
     */
    fun offsets(keys: Map<Char, Pt>, keyWidth: Float): Map<Char, Pt> {
        var uses = 0f; var x = 0f; var dx = 0f; var dy = 0f
        val known = habits.mapNotNull { (letter, habit) -> keys[letter]?.let { it.x / keyWidth to habit } }
        for ((at, habit) in known) { uses += habit.uses; x += habit.uses * at; dx += habit.uses * habit.x; dy += habit.uses * habit.y }
        if (uses == 0f) return emptyMap()
        val middle = x / uses
        var spread = 0f; var tilt = 0f
        for ((at, habit) in known) {
            spread += habit.uses * (at - middle) * (at - middle)
            tilt += habit.uses * (at - middle) * (habit.x - dx / uses)
        }
        val slope = tilt / (spread + CAUTION * SPREAD)
        val shiftX = dx / (uses + CAUTION)
        val shiftY = dy / (uses + CAUTION)
        return keys.mapValues { (letter, key) ->
            val habit = habits[letter]
            val own = habit?.uses ?: 0f
            val line = shiftX + slope * (key.x / keyWidth - middle)
            Pt((own * (habit?.x ?: 0f) + PULL * line) / (own + PULL), (own * (habit?.y ?: 0f) + PULL * shiftY) / (own + PULL))
        }
    }

    fun clear() = habits.clear()

    fun snapshot(): String = habits.entries.joinToString("|") { (letter, habit) -> "$letter ${habit.uses} ${habit.x} ${habit.y}" }

    companion object {
        private const val FILE = "yboard_finger"
        private val cache = HashMap<String, FingerMap>()

        /** Each [grip] has its own map: the language, one or two hands, and an upright or wide screen. */
        fun get(context: Context, grip: String): FingerMap = synchronized(cache) {
            cache.getOrPut(grip) {
                val file = file(context)
                FingerMap(file.getString(grip, null)) { file.edit().putString(grip, it).apply() }
            }
        }

        fun clearAll(context: Context) = synchronized(cache) {
            cache.values.forEach { it.clear() }
            file(context).edit().clear().apply()
        }

        /** Every map as it is stored, by grip. */
        fun export(context: Context): Map<String, String> = file(context).texts()

        fun restore(context: Context, maps: Map<String, String>) = synchronized(cache) {
            file(context).replaceTexts(maps)
            cache.forEach { (grip, map) -> map.load(maps[grip]) }
        }

        private fun file(context: Context) =
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

        /** Older swipes fade once a letter has this many, so a new grip or phone case is picked up. */
        private const val MEMORY = 60f
        /** Examples that count for the common line before a letter has its own. */
        private const val PULL = 4f
        /** Examples without any offset that every map starts with. */
        private const val CAUTION = 20f
        /** Usual squared distance of a letter from the middle of the keyboard, in key widths. */
        private const val SPREAD = 8f
        private const val FAR = 1.6f
        private const val STEP = 0.05f

        private fun dense(path: List<Pt>): List<Pt> {
            val out = ArrayList<Pt>()
            path.firstOrNull()?.let(out::add)
            for ((a, b) in path.zipWithNext()) {
                val parts = ceil(hypot(b.x - a.x, b.y - a.y) / STEP).toInt().coerceIn(1, 200)
                for (i in 1..parts) out.add(Pt(a.x + (b.x - a.x) * i / parts, a.y + (b.y - a.y) * i / parts))
            }
            return out
        }

        /** The point of [line] that belongs to each key: in order, closest overall, first and last point fixed. */
        private fun align(keys: List<Pt>, line: List<Pt>): IntArray {
            val from = Array(keys.size) { IntArray(line.size) }
            var previous = FloatArray(line.size) { if (it == 0) 0f else Float.POSITIVE_INFINITY }
            for (key in 1 until keys.size) {
                val row = FloatArray(line.size)
                var best = Float.POSITIVE_INFINITY
                var at = 0
                for (i in line.indices) {
                    if (previous[i] < best) { best = previous[i]; at = i }
                    val dx = line[i].x - keys[key].x
                    val dy = line[i].y - keys[key].y
                    row[i] = best + dx * dx + dy * dy
                    from[key][i] = at
                }
                previous = row
            }
            val chosen = IntArray(keys.size)
            var at = line.lastIndex
            for (key in keys.lastIndex downTo 0) { chosen[key] = at; at = from[key][at] }
            return chosen
        }
    }
}
