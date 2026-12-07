package com.iamxz.simplessh.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.iamxz.simplessh.BuildConfig
import com.iamxz.simplessh.R
import com.iamxz.simplessh.databinding.ActivitySettingsBinding
import com.iamxz.simplessh.util.AppLanguage
import com.iamxz.simplessh.util.applySystemBarAndImeInsets

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.root.applySystemBarAndImeInsets()

        binding.aboutValue.text = getString(R.string.settings_version_value, BuildConfig.VERSION_NAME)
        binding.languageRow.setOnClickListener { showLanguageDialog() }
        binding.aboutRow.setOnClickListener { showAboutDialog() }
        binding.licensesRow.setOnClickListener {
            startActivity(Intent(this, LicensesActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        binding.languageValue.text =
            getString(languageLabelRes(AppLanguage.current()))
    }

    private fun showLanguageDialog() {
        val current = AppLanguage.current()
        val labels = AppLanguage.TAGS.map { getString(languageLabelRes(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_language)
            .setSingleChoiceItems(labels, AppLanguage.TAGS.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                dialog.dismiss()
                val selected = AppLanguage.TAGS[which]
                if (selected != AppLanguage.current()) AppLanguage.apply(selected)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAboutDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_about)
            .setMessage(
                getString(
                    R.string.about_message,
                    getString(R.string.app_name),
                    BuildConfig.VERSION_NAME
                )
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun languageLabelRes(tag: String): Int = when (tag) {
        AppLanguage.ENGLISH -> R.string.language_english
        AppLanguage.CHINESE -> R.string.language_chinese
        else -> R.string.language_system
    }
}
