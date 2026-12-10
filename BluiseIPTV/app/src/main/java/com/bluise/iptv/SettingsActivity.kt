package com.bluise.iptv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bluise.iptv.core.BackupHelper
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.PlayerEngine

class SettingsActivity : AppCompatActivity() {

    private val backupLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    BackupHelper.backupData(this, uri)
                }
            }
        }

    private val restoreLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    val success = BackupHelper.restoreData(this, uri)
                    if (success) {
                        val intent = packageManager.getLaunchIntentForPackage(packageName)
                        intent?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        startActivity(intent)
                        finish()
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            addView(layout)
        }

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            layout.setPadding(50 + bars.left, 50 + bars.top, 50 + bars.right, 50 + bars.bottom)
            insets
        }

        // ==========================================
        // VIDEO QUALITY
        // ==========================================
        val title = TextView(this).apply {
            text = "Video Quality Settings"
            textSize = 24f
            setTextColor(Color.YELLOW)
            gravity = Gravity.CENTER
        }
        layout.addView(title)

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, 30, 0, 30)
        }

        val rbAuto = createRadio("Auto Quality (Adaptive)")
        val rbLow = createRadio("Data Saver / Buffer Fix (Force Low)")
        val rbHigh = createRadio("High Priority (Force Highest Bitrate)")
        radioGroup.addView(rbAuto)
        radioGroup.addView(rbLow)
        radioGroup.addView(rbHigh)
        layout.addView(radioGroup)

        // ==========================================
        // AUTO FRAME RATE (TV SMOOTHNESS)
        // ==========================================
        addSectionSpacer(layout, 40)

        val afrTitle = TextView(this).apply {
            text = "Auto Frame Rate (Match TV Hz)"
            textSize = 22f
            setTextColor(Color.parseColor("#FF9800"))
            gravity = Gravity.CENTER
        }
        layout.addView(afrTitle)

        val afrGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, 20, 0, 20)
        }

        val rbAfrOff = createRadio("Off (Default - Fast Channel Zapping)")
        val rbAfrOn = createRadio("On (Match Content FPS - HDMI Switch on Change)")
        afrGroup.addView(rbAfrOff)
        afrGroup.addView(rbAfrOn)
        layout.addView(afrGroup)

        // ==========================================
        // EPG GUIDE URL
        // ==========================================
        addSectionSpacer(layout, 40)

        val epgTitle = TextView(this).apply {
            text = "EPG Guide URL (XMLTV / .xml.gz)"
            textSize = 22f
            setTextColor(Color.parseColor("#00BCD4"))
            gravity = Gravity.CENTER
        }
        layout.addView(epgTitle)

        val etEpgUrl = EditText(this).apply {
            id = View.generateViewId()
            hint = "Enter EPG XMLTV URL (leave empty to disable)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#2A2A2A"))
            setPadding(24, 24, 24, 24)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 24, 0, 12) }
        }
        layout.addView(etEpgUrl)

        val btnClearEpg = Button(this).apply {
            id = View.generateViewId()
            text = "Clear EPG URL"
            setBackgroundColor(Color.parseColor("#333333"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 12) }
        }
        layout.addView(btnClearEpg)

        // ==========================================
        // DNS OVER HTTPS (DoH)
        // ==========================================
        addSectionSpacer(layout, 40)

        val dohTitle = TextView(this).apply {
            text = "DNS-over-HTTPS (DoH)"
            textSize = 22f
            setTextColor(Color.GREEN)
            gravity = Gravity.CENTER
        }
        layout.addView(dohTitle)

        val dohGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, 20, 0, 20)
        }

        val rbDohOff = createRadio("Off (System DNS)")
        val rbDohCloudflare = createRadio("Cloudflare (1.1.1.1)")
        val rbDohGoogle = createRadio("Google (8.8.8.8)")
        val rbDohAdguard = createRadio("AdGuard DNS")
        dohGroup.addView(rbDohOff)
        dohGroup.addView(rbDohCloudflare)
        dohGroup.addView(rbDohGoogle)
        dohGroup.addView(rbDohAdguard)
        layout.addView(dohGroup)

        val btnSave = Button(this).apply {
            id = View.generateViewId()
            text = "Save Settings"
            setBackgroundColor(Color.DKGRAY)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 30, 0, 0) }
        }
        layout.addView(btnSave)

        // ==========================================
        // BACKUP & RESTORE
        // ==========================================
        addSectionSpacer(layout, 60)

        val backupTitle = TextView(this).apply {
            text = "Backup & Restore"
            textSize = 24f
            setTextColor(Color.CYAN)
            gravity = Gravity.CENTER
        }
        layout.addView(backupTitle)

        val btnBackup = Button(this).apply {
            id = View.generateViewId()
            text = "Backup Settings & Playlist"
            setBackgroundColor(Color.parseColor("#2C3E50"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 30, 0, 0) }
        }
        layout.addView(btnBackup)

        val btnRestore = Button(this).apply {
            id = View.generateViewId()
            text = "Restore Settings"
            setBackgroundColor(Color.parseColor("#2C3E50"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 20, 0, 0) }
        }
        layout.addView(btnRestore)

        setContentView(scrollView)

        // ==========================================
        // POPULATE STATE & LISTENERS
        // ==========================================
        val videoMode = prefs.getInt("video_mode", 0)
        when (videoMode) {
            1 -> rbLow.isChecked = true
            2 -> rbHigh.isChecked = true
            else -> rbAuto.isChecked = true
        }

        val matchFrameRate = prefs.getBoolean(PlayerEngine.KEY_MATCH_FRAME_RATE, false)
        if (matchFrameRate) rbAfrOn.isChecked = true else rbAfrOff.isChecked = true

        val initialEpgUrl = EpgManager.getConfiguredEpgUrl(this)
        etEpgUrl.setText(initialEpgUrl)

        val dohMode = prefs.getInt(PlayerEngine.KEY_DOH_MODE, PlayerEngine.DOH_OFF)
        when (dohMode) {
            PlayerEngine.DOH_CLOUDFLARE -> rbDohCloudflare.isChecked = true
            PlayerEngine.DOH_GOOGLE -> rbDohGoogle.isChecked = true
            PlayerEngine.DOH_ADGUARD -> rbDohAdguard.isChecked = true
            else -> rbDohOff.isChecked = true
        }

        val isTvMode = (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        if (isTvMode) {
            val focusableViews = listOf<View>(
                rbAuto, rbLow, rbHigh,
                rbAfrOff, rbAfrOn,
                etEpgUrl, btnClearEpg,
                rbDohOff, rbDohCloudflare, rbDohGoogle, rbDohAdguard,
                btnSave, btnBackup, btnRestore
            )

            rbHigh.nextFocusDownId = rbAfrOff.id
            rbAfrOff.nextFocusUpId = rbHigh.id
            rbAfrOn.nextFocusDownId = etEpgUrl.id
            etEpgUrl.nextFocusUpId = rbAfrOn.id
            etEpgUrl.nextFocusDownId = btnClearEpg.id
            btnClearEpg.nextFocusUpId = etEpgUrl.id
            btnClearEpg.nextFocusDownId = rbDohOff.id
            rbDohOff.nextFocusUpId = btnClearEpg.id
            rbDohAdguard.nextFocusDownId = btnSave.id
            btnSave.nextFocusUpId = rbDohAdguard.id
            btnSave.nextFocusDownId = btnBackup.id
            btnBackup.nextFocusUpId = btnSave.id
            btnBackup.nextFocusDownId = btnRestore.id
            btnRestore.nextFocusUpId = btnBackup.id

            val focusListener = View.OnFocusChangeListener { v, hasFocus ->
                val defaultBgColor = when (v) {
                    btnBackup, btnRestore -> Color.parseColor("#2C3E50")
                    btnSave -> Color.DKGRAY
                    btnClearEpg -> Color.parseColor("#333333")
                    etEpgUrl -> Color.parseColor("#2A2A2A")
                    else -> Color.TRANSPARENT
                }
                if (hasFocus) {
                    val strokeColor = if (v == etEpgUrl) Color.parseColor("#00BCD4") else Color.parseColor("#FFC107")
                    val focusedFill = if (v == etEpgUrl) Color.parseColor("#333333") else Color.parseColor("#444444")
                    v.background = GradientDrawable().apply {
                        setColor(focusedFill)
                        setStroke(4, strokeColor)
                        cornerRadius = 8f
                    }
                } else {
                    v.setBackgroundColor(defaultBgColor)
                }
            }

            focusableViews.forEach {
                it.isFocusable = true
                it.onFocusChangeListener = focusListener
            }

            when (videoMode) {
                1 -> rbLow.requestFocus()
                2 -> rbHigh.requestFocus()
                else -> rbAuto.requestFocus()
            }
        }

        btnClearEpg.setOnClickListener {
            etEpgUrl.setText("")
        }

        fun saveSettings(isExplicitSave: Boolean) {
            val currentMode = prefs.getInt("video_mode", 0)
            val modeToSave = when {
                rbLow.isChecked -> 1
                rbHigh.isChecked -> 2
                else -> 0
            }

            val currentAfr = prefs.getBoolean(PlayerEngine.KEY_MATCH_FRAME_RATE, false)
            val afrToSave = rbAfrOn.isChecked

            val currentDoh = prefs.getInt(PlayerEngine.KEY_DOH_MODE, PlayerEngine.DOH_OFF)
            val dohToSave = when {
                rbDohCloudflare.isChecked -> PlayerEngine.DOH_CLOUDFLARE
                rbDohGoogle.isChecked -> PlayerEngine.DOH_GOOGLE
                rbDohAdguard.isChecked -> PlayerEngine.DOH_ADGUARD
                else -> PlayerEngine.DOH_OFF
            }

            val currentEpg = EpgManager.getConfiguredEpgUrl(this)
            val newEpg = etEpgUrl.text.toString().trim()

            var hasChanges = false
            val editor = prefs.edit()
            if (currentMode != modeToSave) {
                editor.putInt("video_mode", modeToSave)
                hasChanges = true
            }
            if (currentAfr != afrToSave) {
                editor.putBoolean(PlayerEngine.KEY_MATCH_FRAME_RATE, afrToSave)
                hasChanges = true
            }
            if (currentDoh != dohToSave) {
                editor.putInt(PlayerEngine.KEY_DOH_MODE, dohToSave)
                PlayerEngine.configureDoh(dohToSave)
                hasChanges = true
            }
            editor.apply()

            if (currentEpg != newEpg) {
                EpgManager.saveConfiguredEpgUrlAndReload(this, newEpg)
                hasChanges = true
            }

            if (isExplicitSave) {
                if (hasChanges) {
                    Toast.makeText(this, "Settings Saved!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "No changes made.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnSave.setOnClickListener { saveSettings(true) }

        btnBackup.setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "bluise_backup_${System.currentTimeMillis()}.json")
            }
            backupLauncher.launch(intent)
        }

        btnRestore.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
            restoreLauncher.launch(intent)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                saveSettings(false)
                finish()
            }
        })
    }

    private fun createRadio(label: String): RadioButton {
        return RadioButton(this).apply {
            id = View.generateViewId()
            text = label
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(20, 16, 20, 16)
        }
    }

    private fun addSectionSpacer(parent: LinearLayout, heightPx: Int) {
        val spacer = View(this)
        spacer.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            heightPx
        )
        parent.addView(spacer)
    }
}
