package com.iamxz.simplessh.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.textfield.TextInputEditText
import com.iamxz.simplessh.MainActivity
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.databinding.ActivityTerminalBinding
import com.iamxz.simplessh.session.TerminalSessionManager
import com.iamxz.simplessh.util.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UiSmokeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearHosts() {
        TerminalSessionManager.closeAll()
        val store = HostStore(context)
        store.load().forEach { store.delete(it.id) }
    }

    @Test
    fun mainActivityStartsEmptyAndOpensEditor() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val list = activity.findViewById<RecyclerView>(R.id.hostList)
        assertEquals(0, list.adapter?.itemCount)
        activity.findViewById<View>(R.id.addButton).performClick()

        val started = shadowOf(activity).peekNextStartedActivity()
        assertNotNull(started)
        assertEquals(HostEditActivity::class.java.name, started.component?.className)
    }

    @Test
    fun hostCanBeCreatedAndIsListed() {
        val editor = Robolectric.buildActivity(HostEditActivity::class.java).setup().get()
        editor.findViewById<TextInputEditText>(R.id.host).setText("example.com")
        editor.findViewById<TextInputEditText>(R.id.username).setText("demo")
        editor.findViewById<TextInputEditText>(R.id.password).setText("secret")
        editor.findViewById<View>(R.id.saveButton).performClick()
        assertTrue(editor.isFinishing)

        val stored = HostStore(context).load().single()
        assertEquals("example.com", stored.host)
        assertEquals("demo", stored.username)
        assertEquals(22, stored.port)
        assertEquals("secret", stored.password)

        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val list = main.findViewById<RecyclerView>(R.id.hostList)
        assertEquals(1, list.adapter?.itemCount) // the saved host
    }

    @Test
    fun hostEditorValidatesRequiredFields() {
        val editor = Robolectric.buildActivity(HostEditActivity::class.java).setup().get()
        editor.findViewById<View>(R.id.saveButton).performClick()
        // Missing host keeps the editor open.
        assertTrue(!editor.isFinishing)
        assertNotNull(editor.findViewById<TextInputEditText>(R.id.host).error)
    }

    @Test
    fun terminalLayoutInflates() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val binding = ActivityTerminalBinding.inflate(activity.layoutInflater)
        assertNotNull(binding.terminalView)
        assertNotNull(binding.overlay)
        assertNotNull(binding.keyCtrl)
    }

    @Test
    fun stringsDefaultToEnglishOutsideChineseLocales() {
        val resources = localizedResources(Locale.JAPAN)
        assertEquals("SimpleSSH", resources.getString(R.string.app_name))
        assertEquals("SSH Hosts", resources.getString(R.string.hosts_title))
    }

    @Test
    fun stringsUseChineseForChineseLocales() {
        val resources = localizedResources(Locale.SIMPLIFIED_CHINESE)
        assertEquals("SimpleSSH", resources.getString(R.string.app_name))
        assertEquals("SSH 主机", resources.getString(R.string.hosts_title))
    }

    @Test
    fun settingsScreenOpensLicenses() {
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()

        assertEquals(
            settings.getString(R.string.language_system),
            settings.findViewById<TextView>(R.id.languageValue).text.toString()
        )
        settings.findViewById<View>(R.id.licensesRow).performClick()

        val started = shadowOf(settings).peekNextStartedActivity()
        assertNotNull(started)
        assertEquals(LicensesActivity::class.java.name, started.component?.className)
    }

    @Test
    fun licensesScreenRendersThirdPartyNotices() {
        val licenses = Robolectric.buildActivity(LicensesActivity::class.java).setup().get()
        val text = licenses.findViewById<TextView>(R.id.licenseText).text.toString()

        assertTrue(text.contains("Apache License"))
        assertTrue(text.contains("JSch"))
        assertTrue(text.contains("Classpath"))
    }

    @Test
    fun languageTagsNormalizeToSupportedOptions() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.normalize(""))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.normalize("en-GB"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.normalize("zh-Hans-CN"))
    }

    @Test
    @Config(sdk = [32])
    fun languageSelectionAppliesToActivities() {
        try {
            AppLanguage.apply(AppLanguage.CHINESE)
            val chinese = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
            assertEquals("设置", chinese.getString(R.string.settings_title))
            assertEquals("简体中文", chinese.findViewById<TextView>(R.id.languageValue).text.toString())

            AppLanguage.apply(AppLanguage.ENGLISH)
            val english = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
            assertEquals("Settings", english.getString(R.string.settings_title))
            assertEquals("English", english.findViewById<TextView>(R.id.languageValue).text.toString())
        } finally {
            AppLanguage.apply(AppLanguage.SYSTEM)
        }
    }

    private fun localizedResources(locale: Locale): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration).resources
    }
}
