package com.iamxz.simplessh.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import androidx.core.view.WindowCompat
import com.iamxz.simplessh.R
import com.iamxz.simplessh.databinding.ActivityLicensesBinding
import com.iamxz.simplessh.util.AppLanguage
import com.iamxz.simplessh.util.applySystemBarAndImeInsets
import java.io.IOException

class LicensesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLicensesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityLicensesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.root.applySystemBarAndImeInsets()

        binding.licenseText.text = HtmlCompat.fromHtml(loadLicenses(), HtmlCompat.FROM_HTML_MODE_LEGACY)
    }

    private fun loadLicenses(): String {
        val asset = if (AppLanguage.isChinese(this)) {
            "open_source_licenses-zh.html"
        } else {
            "open_source_licenses.html"
        }
        return try {
            assets.open(asset).bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            getString(R.string.licenses_load_failed)
        }
    }
}
