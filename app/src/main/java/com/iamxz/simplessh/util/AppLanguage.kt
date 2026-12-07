package com.iamxz.simplessh.util

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** App language selection backed by AppCompat's per-app locale storage. */
object AppLanguage {

    const val SYSTEM = ""
    const val ENGLISH = "en"
    const val CHINESE = "zh-CN"

    val TAGS = listOf(SYSTEM, ENGLISH, CHINESE)

    fun current(): String = normalize(AppCompatDelegate.getApplicationLocales().toLanguageTags())

    fun apply(tag: String) {
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(tag)
            }
        )
    }

    fun isChinese(context: Context): Boolean {
        val tag = current()
        val language = if (tag == SYSTEM) {
            context.resources.configuration.locales[0].language
        } else {
            Locale.forLanguageTag(tag).language
        }
        return language == "zh"
    }

    fun normalize(tag: String): String = when {
        tag.isEmpty() -> SYSTEM
        Locale.forLanguageTag(tag).language == "en" -> ENGLISH
        Locale.forLanguageTag(tag).language == "zh" -> CHINESE
        else -> tag
    }
}
