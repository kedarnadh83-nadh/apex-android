package com.apex.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.action == Intent.ACTION_ASSIST) {
            launchApex(null)
            finish()
            return
        }

        val prefs = getSharedPreferences("apex_prefs", Context.MODE_PRIVATE)
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        val title = TextView(this).apply {
            text = "Apex"
            textSize = 28f
        }
        val subtitle = TextView(this).apply {
            text = "Skydive-style voice & screen agent (Android 7.0–14+, native Android 11 screenshot fallback)"
            textSize = 13f
            setPadding(0, (4 * dp).toInt(), 0, (16 * dp).toInt())
        }

        val overlayBtn = Button(this).apply {
            text = "1. Allow Top-Center Pill Overlay"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }

        val accBtn = Button(this).apply {
            text = "2. Enable Apex Accessibility"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val micBtn = Button(this).apply {
            text = "3. Allow Microphone"
            setOnClickListener {
                val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                ActivityCompat.requestPermissions(this@MainActivity, perms.toTypedArray(), 10)
            }
        }

        val goalInput = EditText(this).apply {
            hint = "Optional typed command (e.g., Open YouTube)"
        }

        val startBtn = Button(this).apply {
            text = "Start Apex Pill"
            setOnClickListener {
                launchApex(goalInput.text.toString().trim().ifEmpty { null })
            }
        }

        val apiUrl = EditText(this).apply {
            hint = "Optional OpenAI-compatible chat completions URL"
            setText(prefs.getString("api_url", ""))
        }
        val apiKey = EditText(this).apply {
            hint = "Optional API key"
            setText(prefs.getString("api_key", ""))
        }
        val modelName = EditText(this).apply {
            hint = "Model name (default: gpt-4o-mini)"
            setText(prefs.getString("model", "gpt-4o-mini"))
        }
        val saveApi = Button(this).apply {
            text = "Save AI Backend Settings"
            setOnClickListener {
                prefs.edit()
                    .putString("api_url", apiUrl.text.toString().trim())
                    .putString("api_key", apiKey.text.toString().trim())
                    .putString("model", modelName.text.toString().trim().ifEmpty { "gpt-4o-mini" })
                    .apply()
            }
        }

        listOf(title, subtitle, overlayBtn, accBtn, micBtn, goalInput, startBtn, apiUrl, apiKey, modelName, saveApi)
            .forEach { root.addView(it) }

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun launchApex(goal: String?) {
        val intent = Intent(this, ApexOverlayService::class.java).apply {
            action = ApexOverlayService.ACTION_START
            if (goal != null) putExtra("goal", goal)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
