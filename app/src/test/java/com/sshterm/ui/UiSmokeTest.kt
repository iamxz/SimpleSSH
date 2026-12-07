package com.sshterm.ui

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.textfield.TextInputEditText
import com.sshterm.MainActivity
import com.sshterm.R
import com.sshterm.data.HostStore
import com.sshterm.databinding.ActivityTerminalBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UiSmokeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearHosts() {
        val store = HostStore(context)
        store.load().forEach { store.delete(it.id) }
    }

    @Test
    fun mainActivityStartsEmptyAndOpensEditor() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val list = activity.findViewById<RecyclerView>(R.id.hostList)
        assertEquals(1, list.adapter?.itemCount) // built-in local terminal entry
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
        assertEquals(2, list.adapter?.itemCount) // local terminal + saved host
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
}
