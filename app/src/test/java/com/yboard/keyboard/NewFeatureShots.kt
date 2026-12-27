package com.yboard.keyboard

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.children
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.yboard.keyboard.keyboard.EmojiChoices
import com.yboard.keyboard.keyboard.EmojiPanel
import com.yboard.keyboard.keyboard.EmojiSearchBar
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.Layouts
import com.yboard.keyboard.keyboard.Mode
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.settings.OneHanded
import com.yboard.keyboard.settings.PressEffect
import com.yboard.keyboard.settings.ThemePresets
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.EmojiSearch
import org.junit.Rule
import org.junit.Test

/** A keyboard at the bottom of a colorful screen. */
internal fun Paparazzi.board(s: YboardSettings, setup: (KeyboardRootView) -> Unit = {}): View {
    val ctx = context
    val frame = FrameLayout(ctx)
    frame.background = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF8EC5FC.toInt(), 0xFFB79CF7.toInt(), 0xFFF7A8C4.toInt()),
    )
    val root = KeyboardRootView(ctx, preview = true)
    root.apply(s)
    root.keyboard.setLayout(Layouts.build(Mode.LETTERS, s.activeLanguage, s.numberRow, true))
    frame.addView(root, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
    ).apply { topMargin = (60 * ctx.resources.displayMetrics.density).toInt() })
    setup(root)
    return frame
}

class NewFeatureShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6,
        theme = "android:Theme.Material.NoActionBar",
        renderingMode = SessionParams.RenderingMode.SHRINK,
    )

    private fun board(s: YboardSettings, setup: (KeyboardRootView) -> Unit = {}): View = paparazzi.board(s, setup)

    @Test fun suggestionStrip() = paparazzi.snapshot(board(YboardSettings()) {
        it.toolbar.setSuggestions(listOf("“helo”", "hello", "help"), 1)
    })

    @Test fun suggestionStripHebrew() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.light, language = "he")) {
        it.toolbar.setSuggestions(listOf("שלומך", "שלום", "שלומי"), 1)
    })

    /** A typed word, a swiped one, and the strip after a space, each with an emoji. */
    @Test fun suggestionStripEmoji() {
        val strips = LinearLayout(paparazzi.context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF202124.toInt()) }
        for ((words, fit) in listOf(
            listOf("pizzas", "pizza", "🍕") to false,
            listOf("congratulate", "congratulations", "congratulation", "🎉") to false,
            listOf("and", "is", "with", "for", ",", "🍕") to true,
            listOf("❤️") to true,
        )) strips.addView(ToolbarView(paparazzi.context).apply {
            applySettings(YboardSettings())
            setSuggestions(words, if (words.size > 1) 1 else -1, fit)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        paparazzi.snapshot(strips)
    }

    @Test fun rgbLights() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.amoled.copy(rgbLights = true))))

    @Test fun wallpaperColors() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.wallpaper)))

    @Test fun emojiSearch() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.aurora)) { root ->
        EmojiSearch.load(root.context)
        val bar = EmojiSearchBar(root.context, {}, {})
        root.showSearchBar(bar)
        bar.text = "heart"
    })

    @Test fun emojiSearchHebrew() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.dark, language = "he")) { root ->
        EmojiSearch.load(root.context)
        val bar = EmojiSearchBar(root.context, {}, {})
        root.showSearchBar(bar)
        bar.text = "לב"
    })

    private fun emojiPanel(s: YboardSettings) = paparazzi.snapshot(board(s) { root ->
        EmojiSearch.load(root.context)
        root.showPanel(EmojiPanel(root.context, {}, {}, {}, {}, {}, {}), null)
    })

    @Test fun emojiPanelWithSearch() = emojiPanel(YboardSettings(theme = ThemePresets.ocean))

    @Test fun emojiPanelHebrew() = emojiPanel(YboardSettings(theme = ThemePresets.light, language = "he"))

    @Test fun emojiPanelWithoutToolbar() = emojiPanel(YboardSettings(toolbar = false))

    /** With the navigation buttons at the side, Android always measures the keyboard twice: for the whole screen, then for its place. */
    @Test fun emojiTabsInLandscape() {
        EmojiSearch.load(paparazzi.context)
        val panel = EmojiPanel(paparazzi.context, {}, {}, {}, {}, {}, {})
        panel.applyTheme(YboardSettings(haptics = false))
        fun layOut() {
            for (width in listOf(2400, 2138)) panel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(714, View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, 2138, 714)
        }
        layOut()
        val tabs = panel.getChildAt(0) as ViewGroup
        val list = panel.getChildAt(1) as ListView
        for (title in listOf("People", "Flags", "Smileys")) {
            tabs.children.first { it.contentDescription == title }.performClick()
            layOut()
            org.junit.Assert.assertEquals(title, (list.getChildAt(0) as TextView).text)
        }
        org.junit.Assert.assertEquals("emoji in a row", 2138 / (48 * panel.resources.displayMetrics.density).toInt(), (list.getChildAt(1) as ViewGroup).childCount)
    }

    @Test fun emojiChoices() {
        EmojiSearch.load(paparazzi.context)
        val boxes = LinearLayout(paparazzi.context).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        for ((emoji, theme) in listOf("🙋🏽‍♀️" to ThemePresets.dark, "👍" to ThemePresets.light, "🧟" to ThemePresets.aurora)) {
            val options = EmojiSearch.list!!.options(emoji)
            boxes.addView(EmojiChoices(paparazzi.context, options, emoji, YboardSettings(theme = theme)) {}, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 36 })
        }
        paparazzi.snapshot(boxes)
    }

    @Test fun emojiRanking() {
        EmojiSearch.load(paparazzi.context)
        val heart = EmojiSearch.search("heart")
        org.junit.Assert.assertEquals("❤️", heart.first())
        for (word in listOf("love", "לב", "אהבה")) org.junit.Assert.assertEquals(word, "❤️", EmojiSearch.search(word).first())
        org.junit.Assert.assertEquals("😂", EmojiSearch.search("lol").first())
        org.junit.Assert.assertEquals("💙", EmojiSearch.search("blue heart").first())
        org.junit.Assert.assertTrue(EmojiSearch.kaomoji(paparazzi.context).size > 100)
        // Emoji suggestions next to typed words.
        val expected = mapOf(
            "pizza" to "🍕", "Pizza" to "🍕", "two pizzas " to "🍕", "פיצה" to "🍕", "והפיצה" to null, "הפיצה" to "🍕",
            "happy birthday!" to "🎂", "מזל טוב! " to "🎉", "איזה מזל" to "🍀", "יום הולדת" to "🎂", "ice cream" to "🍦", "צ’יפס" to "🍟",
            "babies" to "👶", "dog" to "🐶", "thank you" to "🙏", "ארה״ב" to "🇺🇸", "לבית ספר" to "🏫",
            "the" to null, "hand" to null, "rates" to null, "למה" to null, "לספר" to null, "בריאות" to null, "pizza\n" to null, "pizza 🍕 " to null, "pizza🍕" to null, "" to null,
        )
        for ((text, emoji) in expected) org.junit.Assert.assertEquals(text, emoji, EmojiSearch.forText(text))
    }

    private fun swipePoints() = (0..80).map { i ->
        val t = i / 80f
        com.yboard.keyboard.text.Pt(120f + t * 840f, 380f + (kotlin.math.sin(t * 2 * Math.PI * 1.2) * 150).toFloat())
    }

    @Test fun swipeTrailThickRainbow() = paparazzi.snapshot(board(YboardSettings(
        theme = ThemePresets.dark, trailColor = com.yboard.keyboard.settings.TrailColor.RAINBOW, trailWidth = 14f,
    )) { it.keyboard.trailForTests(swipePoints()) })

    @Test fun swipeTrailDefault() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.liquidGlass)) {
        it.keyboard.trailForTests(swipePoints())
    })

    @Test fun hebrewToolbar() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.dark, language = "he")))

    @Test fun emailKeyboardDomains() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.light)) {
        it.keyboard.setLayout(Layouts.build(Mode.LETTERS, "en", numberRow = false, multiLang = true, email = true))
        it.toolbar.setSuggestions(listOf("@walla.co.il", "@gmail.com", "@hotmail.com"), 1)
    })

    @Test fun emailKeyboardEmptyBox() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.midnight)) {
        it.keyboard.setLayout(Layouts.build(Mode.LETTERS, "en", numberRow = false, multiLang = true, email = true))
    })

    @Test fun emailKeyboardHebrew() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.dark)) {
        it.keyboard.setLayout(Layouts.build(Mode.LETTERS, "he", numberRow = false, multiLang = true, email = true))
    })

    /** The tallest keys, the largest letters and the narrow one-handed keyboard: every word still fits its key. */
    @Test fun emailKeyboardLargestText() = paparazzi.snapshot(board(YboardSettings(
        theme = ThemePresets.light.copy(fontScale = 1.4f), heightScale = 1.35f, oneHanded = OneHanded.RIGHT,
    )) {
        it.keyboard.setLayout(Layouts.build(Mode.LETTERS, "en", numberRow = false, multiLang = true, email = true))
    })

    /** Where logins / codes go. On the phone Android draws the chips; plain pills stand in for them here. */
    @Test fun autofillStripMock() = paparazzi.snapshot(board(YboardSettings(theme = ThemePresets.dark)) { root ->
        val ctx = paparazzi.context
        val d = ctx.resources.displayMetrics.density
        val t = root.settings.theme
        fun pill(text: String) = android.widget.TextView(ctx).apply {
            this.text = text
            textSize = 15f
            setTextColor(t.textColor)
            gravity = Gravity.CENTER
            setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            height = (34 * d).toInt()
            background = GradientDrawable().apply {
                cornerRadius = 17 * d
                setColor(com.yboard.keyboard.ime.AutofillChips.chipColor(t))
            }
        }
        root.showAutofill(listOf(pill("🔑 dana.levi@gmail.com  ••••••"), pill("dana_l  ••••••"), pill("💬 482913")), listOf(pill("🔑")))
    })

    @Test fun glowEffectTheme() = paparazzi.snapshot(board(YboardSettings(
        theme = ThemePresets.neon.copy(pressEffect = PressEffect.GLOW, rgbLights = false)
    )))
}
