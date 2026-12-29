package org.anandram.xwordapp

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "SettingsActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings)
        applySystemBarInsets()

        title = getString(R.string.settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val listView = findViewById<ListView>(R.id.settings_list)
        listView.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_list_item_1,
                listOf(getString(R.string.google_drive), getString(R.string.about),
                        getString(R.string.email_diagnostic_logs)))

        listView.setOnItemClickListener { _, _, position, _ ->
            when (position) {
                0 -> startActivity(Intent(this, DriveSettingsActivity::class.java))
                1 -> showAboutDialog()
                2 -> emailDiagnostics()
            }
        }
    }

    /** Builds the diagnostic bundle off the UI thread, then hands it to a mail app. */
    private fun emailDiagnostics() {
        Toast.makeText(this, R.string.diagnostics_preparing, Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val zip = Diagnostics.createBundle(this)
                FirebaseStats.log("diagnostics_email")
                runOnUiThread { shareDiagnostics(zip) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to build diagnostic bundle", e)
                FirebaseStats.recordException(e, "diagnostics_bundle")
                runOnUiThread {
                    Toast.makeText(this, R.string.diagnostics_failed,
                            Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun shareDiagnostics(zip: File) {
        val uri = FileProvider.getUriForFile(this,
                "${packageName}.fileprovider", zip)
        val send = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_SUBJECT,
                    getString(R.string.diagnostics_subject, android.os.Build.MODEL))
            putExtra(Intent.EXTRA_TEXT, getString(R.string.diagnostics_body))
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(send,
                    getString(R.string.email_diagnostic_logs)))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No email app found for diagnostic bundle", e)
            Toast.makeText(this, R.string.diagnostics_no_email_app,
                    Toast.LENGTH_LONG).show()
        }
    }

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
                .setTitle(R.string.about)
                .setMessage(getString(R.string.about_message, BuildConfig.VERSION_NAME))
                .setPositiveButton(R.string.close, null)
                .show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}