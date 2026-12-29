package com.ne8gm.mobileagent

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var serviceStatus: TextView
    private lateinit var inputCommand: EditText
    private lateinit var logView: TextView
    private lateinit var providerGroup: RadioGroup
    private lateinit var inputApiKey: EditText
    private lateinit var inputModel: EditText
    private lateinit var inputBaseUrl: EditText
    private lateinit var cbVision: CheckBox
    private lateinit var cbSpeak: CheckBox

    private var autoRunAfterVoice = false

    private val speechLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (res.resultCode == RESULT_OK && !text.isNullOrBlank()) {
                inputCommand.setText(text)
                if (autoRunAfterVoice) runCommand()
            }
            autoRunAfterVoice = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        serviceStatus = findViewById(R.id.serviceStatus)
        inputCommand = findViewById(R.id.inputCommand)
        logView = findViewById(R.id.logView)
        providerGroup = findViewById(R.id.providerGroup)
        inputApiKey = findViewById(R.id.inputApiKey)
        inputModel = findViewById(R.id.inputModel)
        inputBaseUrl = findViewById(R.id.inputBaseUrl)
        cbVision = findViewById(R.id.cbVision)
        cbSpeak = findViewById(R.id.cbSpeak)

        loadSettings()

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener { openAccessibilitySettings() }
        findViewById<Button>(R.id.btnMic).setOnClickListener { startVoice(autoRun = false) }
        findViewById<Button>(R.id.btnRun).setOnClickListener { runCommand() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            AgentService.instance?.stopTask()
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            saveSettings()
            Toast.makeText(this, "اتحفظ ✅", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            AgentService.logBuffer.setLength(0)
            logView.text = ""
        }
        providerGroup.setOnCheckedChangeListener { _, id ->
            inputBaseUrl.isEnabled = id == R.id.rbOpenAi
            inputModel.hint = if (id == R.id.rbOpenAi) "Model (مثلا ${Prefs.DEFAULT_OPENAI_MODEL})"
            else "Model (مثلا ${Prefs.DEFAULT_GEMINI_MODEL})"
        }

        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_VOICE, false) == true) {
            intent.removeExtra(EXTRA_VOICE)
            startVoice(autoRun = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshServiceStatus()
        logView.text = AgentService.logBuffer.toString()
        AgentService.logListener = {
            logView.text = AgentService.logBuffer.toString()
            (logView.parent?.parent as? ScrollView)?.post {
                (logView.parent.parent as ScrollView).smoothScrollTo(0, logView.bottom)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        AgentService.logListener = null
        saveSettings()
    }

    private fun refreshServiceStatus() {
        if (AgentService.instance != null) {
            serviceStatus.text = "✅ خدمة الوصول شغالة – جاهز"
            serviceStatus.setBackgroundColor(0x2210B981)
        } else {
            serviceStatus.text = "❌ خدمة الوصول مش متفعلة. دوس على الزرار اللي تحت وفعّل «Mobile Agent».\n" +
                "لو الاختيار رمادي: Settings › Apps › Mobile Agent › ⋮ › Allow restricted settings"
            serviceStatus.setBackgroundColor(0x22EF4444)
        }
    }

    private fun loadSettings() {
        providerGroup.check(if (prefs.provider == Prefs.PROVIDER_OPENAI) R.id.rbOpenAi else R.id.rbGemini)
        inputBaseUrl.isEnabled = prefs.provider == Prefs.PROVIDER_OPENAI
        inputApiKey.setText(prefs.apiKey)
        inputModel.setText(prefs.model)
        inputBaseUrl.setText(prefs.baseUrl)
        cbVision.isChecked = prefs.vision
        cbSpeak.isChecked = prefs.speak
    }

    private fun saveSettings() {
        val newProvider = if (providerGroup.checkedRadioButtonId == R.id.rbOpenAi) Prefs.PROVIDER_OPENAI
        else Prefs.PROVIDER_GEMINI
        val providerChanged = newProvider != prefs.provider
        prefs.provider = newProvider
        prefs.apiKey = inputApiKey.text.toString()
        val typedModel = inputModel.text.toString().trim()
        val wasDefault = typedModel == Prefs.DEFAULT_GEMINI_MODEL || typedModel == Prefs.DEFAULT_OPENAI_MODEL
        prefs.model = if (providerChanged && wasDefault) "" else typedModel
        inputModel.setText(prefs.model)
        prefs.baseUrl = inputBaseUrl.text.toString()
        prefs.vision = cbVision.isChecked
        prefs.speak = cbSpeak.isChecked
    }

    private fun runCommand() {
        val goal = inputCommand.text.toString().trim()
        if (goal.isEmpty()) {
            Toast.makeText(this, "اكتب الأمر الأول", Toast.LENGTH_SHORT).show()
            return
        }
        saveSettings()
        if (prefs.apiKey.isBlank()) {
            Toast.makeText(this, "حط الـ API key في الإعدادات تحت", Toast.LENGTH_LONG).show()
            inputApiKey.requestFocus()
            return
        }
        val svc = AgentService.instance
        if (svc == null) {
            Toast.makeText(this, "فعّل خدمة الوصول الأول", Toast.LENGTH_LONG).show()
            openAccessibilitySettings()
            return
        }
        svc.startTask(goal)
    }

    private fun startVoice(autoRun: Boolean) {
        autoRunAfterVoice = autoRun
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "قول الأمر…")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            autoRunAfterVoice = false
            Toast.makeText(this, "التعرف على الصوت مش متاح على الجهاز ده", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    companion object {
        const val EXTRA_VOICE = "voice"
    }
}
