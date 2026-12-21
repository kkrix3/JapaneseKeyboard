package com.kazumaproject.markdownhelperkeyboard.setting_activity

import com.kazumaproject.custom_keyboard.feedback.InputCharacterPopPreferences
import com.kazumaproject.custom_keyboard.feedback.InputCharacterPopSettings
import com.kazumaproject.custom_keyboard.feedback.PopColorMode
import com.kazumaproject.custom_keyboard.feedback.PopEasing
import com.kazumaproject.markdownhelperkeyboard.R
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferenceInputCharacterPopSettingTest {
    @Test fun allParametersPersistRestoreFromBackupAndRecoverInvalidValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        AppPreference.init(context)
        assertEquals(InputCharacterPopSettings(), AppPreference.inputCharacterPopSettings)
        val custom = InputCharacterPopSettings(1500, 400, 10, 0, 100, 100,
            PopEasing.EASE_IN_OUT, PopEasing.LINEAR, 0, atCursor = true, cursorRight = true,
            cursorGapDp = 19, colorMode = PopColorMode.INVERTED, outlineWidthTenthsDp = 13,
            outlineOpacityPercent = 52, outlineBlurTenthsDp = 7)
        AppPreference.inputCharacterPopSettings = custom
        AppPreference.init(context)
        assertEquals(custom, AppPreference.inputCharacterPopSettings)
        val backup = AppPreference.exportAllToJson()
        AppPreference.inputCharacterPopSettings = InputCharacterPopSettings()
        AppPreference.importAllFromJson(backup)
        assertEquals(custom, AppPreference.inputCharacterPopSettings)
        prefs.edit().putInt("input_character_pop_duration_ms", -1)
            .putInt("input_character_pop_distance_dp", 999)
            .putString("input_character_pop_scale_easing", "bad")
            .putString("input_character_pop_position", "unsupported")
            .putBoolean("input_character_pop_color_mode", false)
            .putString("input_character_pop_cursor_gap_dp", "wrong type")
            .putInt("input_character_pop_outline_opacity", 121)
            .putString("input_character_pop_start_scale", "wrong type").commit()
        val safe = AppPreference.inputCharacterPopSettings
        assertEquals(50, safe.durationMs); assertEquals(100, safe.distanceDp)
        assertEquals(PopEasing.EASE_OUT, safe.scaleEasing)
        assertEquals(100, safe.startScalePercent)
        assertFalse(safe.atCursor)
        assertFalse(safe.cursorRight)
        assertEquals(PopColorMode.EDITOR, safe.colorMode)
        assertEquals(6, safe.cursorGapDp)
        assertEquals(100, safe.outlineOpacityPercent)
        InputCharacterPopPreferences.prepareForThemeScreen(prefs)
        assertEquals(6, prefs.getInt("input_character_pop_cursor_gap_dp", -1))
        assertEquals("editor", prefs.getString("input_character_pop_color_mode", null))
        assertEquals(safe, AppPreference.inputCharacterPopSettings)
        prefs.edit().clear().commit()
    }

    @Test fun oldBackupsKeepThePreviousColorChoiceBeforeAndAfterOpeningSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val old = "input_character_pop_follow_editor_color"
        val mode = "input_character_pop_color_mode"
        AppPreference.init(context)
        for ((follow, expected) in listOf(false to PopColorMode.KEYBOARD, true to PopColorMode.EDITOR)) {
            prefs.edit().clear().putString("input_character_pop_position", "cursor").putBoolean(old, follow).commit()
            val backup = AppPreference.exportAllToJson()
            AppPreference.inputCharacterPopSettings = InputCharacterPopSettings(colorMode = PopColorMode.AUTO)
            AppPreference.importAllFromJson(backup)
            val settings = AppPreference.inputCharacterPopSettings
            assertEquals(InputCharacterPopSettings(atCursor = true, colorMode = expected), settings)
            InputCharacterPopPreferences.prepareForThemeScreen(prefs)
            assertFalse(prefs.contains(old))
            assertEquals(expected.preferenceValue, prefs.getString(mode, null))
            assertEquals(settings, AppPreference.inputCharacterPopSettings)
        }
        prefs.edit().putString(mode, "system").putBoolean(old, false).commit()
        InputCharacterPopPreferences.prepareForThemeScreen(prefs)
        assertEquals(PopColorMode.SYSTEM, AppPreference.inputCharacterPopSettings.colorMode)
        prefs.edit().clear().commit()
    }

    @Test fun themeEditorExposesDefaultsLimitsAndDependencies() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val android = "http://schemas.android.com/apk/res/android"
        val app = "http://schemas.android.com/apk/res-auto"
        val expected = mapOf(
            "duration_ms" to listOf(280, 50, 1500, 10),
            "start_scale" to listOf(100, 10, 400, 5), "end_scale" to listOf(180, 10, 400, 5),
            "start_opacity" to listOf(100, 0, 100, 1), "end_opacity" to listOf(0, 0, 100, 1),
            "fade_start" to listOf(20, 0, 100, 1), "distance_dp" to listOf(20, 0, 100, 1),
            "cursor_gap_dp" to listOf(6, 0, 48, 1),
            "outline_width_tenths_dp" to listOf(8, 0, 30, 1),
            "outline_opacity" to listOf(75, 0, 100, 1),
            "outline_blur_tenths_dp" to listOf(4, 0, 40, 1))
        val found = mutableSetOf<String>()
        context.resources.getXml(R.xml.pref_theme).use { parser ->
            while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                val key = parser.getAttributeValue(android, "key") ?: continue
                val suffix = key.removePrefix("input_character_pop_")
                if (suffix == "color_mode" || suffix == "position") {
                    val choices = if (suffix == "color_mode") PopColorMode.entries.map { it.preferenceValue }
                        else listOf("key", "cursor", "cursor_right")
                    assertEquals("input_character_pop_animation_preference", parser.getAttributeValue(android, "dependency"))
                    assertEquals(choices.first(), parser.getAttributeValue(android, "defaultValue"))
                    val values = parser.getAttributeResourceValue(android, "entryValues", 0)
                    val entries = parser.getAttributeResourceValue(android, "entries", 0)
                    assertEquals(choices, context.resources.getStringArray(values).toList())
                    assertEquals(choices.size, context.resources.getStringArray(entries).size)
                    found += suffix
                    continue
                }
                val spec = expected[suffix] ?: continue
                found += suffix
                assertEquals("input_character_pop_animation_preference", parser.getAttributeValue(android, "dependency"))
                assertEquals(spec[0], parser.getAttributeIntValue(android, "defaultValue", -1))
                assertEquals(spec[1], parser.getAttributeIntValue(app, "min", -1))
                assertEquals(spec[2], parser.getAttributeIntValue(android, "max", -1))
                assertEquals(spec[3], parser.getAttributeIntValue(app, "seekBarIncrement", -1))
            }
        }
        assertEquals(expected.keys + "position" + "color_mode", found)
    }

    @Test fun defaultsOffPersistsAndSurvivesBackupWithoutChangingTouchEffect() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        AppPreference.init(context)
        assertFalse(AppPreference.input_character_pop_animation_preference)
        val effect = AppPreference.keyboard_touch_effect_type_preference
        AppPreference.input_character_pop_animation_preference = true
        AppPreference.init(context)
        assertTrue(AppPreference.input_character_pop_animation_preference)
        val backup = AppPreference.exportAllToJson()
        AppPreference.input_character_pop_animation_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.input_character_pop_animation_preference)
        assertEquals(effect, AppPreference.keyboard_touch_effect_type_preference)
        prefs.edit().clear().commit()
    }
}
