package com.otcfriend.bot

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var ruleEngine: RuleEngine
    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var stakeInput: EditText
    private lateinit var statusView: TextView

    companion object {
        private const val REQ_PERMISSIONS = 200
        private const val REQ_OVERLAY = 201
        private const val REQ_PROJECTION = 202
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ruleEngine = RuleEngine(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val title = TextView(this).apply {
            text = "🤖 OTC Friend Bot"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        }

        val subtitle = TextView(this).apply {
            text = "নিয়ম: দিনে সর্বোচ্চ ৩ ট্রেড | ২ লসেই হার্ড-লক | ১ম লসে ডাবল ($) রিকভারি।\nপ্রথমে সবসময় Quotex Demo-তে টেস্ট করবে!"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setPadding(0, 12, 0, 32)
        }

        root.addView(title)
        root.addView(subtitle)

        apiKeyInput = labeledInput("Gemini API Key (AI Studio থেকে ফ্রি নিন):", ruleEngine.getApiKey(), false, root)
        modelInput = labeledInput("Gemini Model ID:", ruleEngine.getModel(), false, root)
        stakeInput = labeledInput("শুরুর Base Stake ($):", ruleEngine.getBaseStake().toInt().toString(), true, root)

        val saveBtn = styledButton("💾 সেটিংস সেভ করুন", "#2563EB") {
            saveInputs()
            Toast.makeText(this, "সেভ হয়েছে!", Toast.LENGTH_SHORT).show()
            updateStatusText()
        }

        val startBtn = styledButton("🚀 দোস্তকে চালু করুন (Live Screen + Floating)", "#16A34A") {
            saveInputs()
            if (ruleEngine.getApiKey().isBlank()) {
                Toast.makeText(this, "আগে Gemini API Key দিন!", Toast.LENGTH_LONG).show()
                return@styledButton
            }
            checkPermissionsAndStart()
        }

        val resetBtn = styledButton("🔄 আজকের ডেমো লক রিসেট করুন (শুধু টেস্টের জন্য)", "#475569") {
            ruleEngine.forceResetForDemo()
            updateStatusText()
            Toast.makeText(this, "সেশন রিসেট করা হয়েছে!", Toast.LENGTH_SHORT).show()
        }

        statusView = TextView(this).apply {
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 14f
            setPadding(0, 32, 0, 16)
        }

        root.addView(saveBtn)
        root.addView(startBtn)
        root.addView(resetBtn)
        root.addView(statusView)

        scroll.addView(root)
        setContentView(scroll)
        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        updateStatusText()
    }

    private fun saveInputs() {
        val stake = stakeInput.text.toString().toDoubleOrNull() ?: 10.0
        ruleEngine.saveSettings(
            apiKey = apiKeyInput.text.toString(),
            model = modelInput.text.toString(),
            baseStake = stake
        )
    }

    private fun updateStatusText() {
        val s = ruleEngine.getState()
        val lockTxt = if (s.isLocked) "🔒 LOCKED (${s.lockReason})" else "✅ ACTIVE"
        statusView.text = "আজকের অবস্থা: $lockTxt\nট্রেড: ${s.trades}/3 | উইন: ${s.wins} | লস: ${s.losses}/2\nপরবর্তী স্টেক: $${s.currentStake.toInt()}"
    }

    private fun checkPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "অন্য অ্যাপের ওপর ভাসার পারমিশন (Display over other apps) অন করুন!", Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
            return
        }
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            checkPermissionsAndStart()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY -> if (Settings.canDrawOverlays(this)) checkPermissionsAndStart()
            REQ_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    val svc = Intent(this, OverlayBotService::class.java).apply {
                        putExtra("resultCode", resultCode)
                        putExtra("data", data)
                    }
                    startForegroundService(svc)
                    Toast.makeText(this, "দোস্ত চালু হয়েছে! এবার Quotex অ্যাপ খোলো।", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "স্ক্রিন শেয়ার পারমিশন ছাড়া চার্ট দেখা যাবে না!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun labeledInput(label: String, defaultVal: String, numeric: Boolean, parent: LinearLayout): EditText {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 24)
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
        }
        val et = EditText(this).apply {
            setText(defaultVal)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 20, 24, 20)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(tv)
        box.addView(et)
        parent.addView(box)
        return et
    }

    private fun styledButton(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hex))
            setPadding(24, 28, 24, 28)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 14, 0, 0) }
            setOnClickListener { onClick() }
        }
    }
}
