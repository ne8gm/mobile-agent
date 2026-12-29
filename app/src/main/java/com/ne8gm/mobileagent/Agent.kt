package com.ne8gm.mobileagent

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The perceive -> think -> act loop. Runs on the main thread (UI node access), network on IO. */
class Agent(private val svc: AgentService) {

    private val prefs = Prefs(svc)
    private val llm = LlmClient(prefs)

    suspend fun run(goal: String) {
        if (prefs.apiKey.isBlank()) {
            svc.finish(false, "حط الـ API key في الإعدادات الأول")
            return
        }
        AgentService.log("🎯 $goal")
        svc.status("🤖 بدأت…")
        svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        delay(900)

        val history = mutableListOf<String>()
        val maxSteps = prefs.maxSteps
        var lastAction = ""
        var repeatCount = 0

        for (step in 1..maxSteps) {
            val screen = svc.readScreen()
            val shot = if (prefs.vision && Build.VERSION.SDK_INT >= 30) svc.captureScreen() else null
            val prompt = buildPrompt(goal, step, maxSteps, history, screen, repeatCount >= 2)

            svc.status("🤖 ($step) بفكر…")
            val reply = try {
                withContext(Dispatchers.IO) { llm.complete(SYSTEM_PROMPT, prompt, shot) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                svc.finish(false, "مشكلة في الاتصال بالموديل: ${e.message}")
                return
            }

            val action = try {
                extractJson(reply)
            } catch (e: Exception) {
                AgentService.log("⚠️ رد مش مفهوم: ${reply.take(200)}")
                history.add("$step. INVALID REPLY (you must reply with exactly one JSON object)")
                continue
            }

            val name = action.optString("action")
            val thought = action.optString("thought")
            val compact = JSONObject(action.toString()).apply { remove("thought") }.toString()
            AgentService.log("[$step] $thought\n   → $compact")

            if (name == "done") {
                svc.finish(action.optBoolean("success", true), action.optString("message", "تم ✅"))
                return
            }

            if (compact == lastAction) repeatCount++ else repeatCount = 0
            lastAction = compact

            svc.status("🤖 ($step) ${describe(action)}")
            val result = try {
                svc.execute(action, screen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "error: ${e.message}"
            }
            AgentService.log("   ← $result")
            history.add("$step. $compact -> $result")
            if (name != "wait") delay(1300)
        }
        svc.finish(false, "خلصت عدد الخطوات المسموح ($maxSteps) من غير ما أكمل المهمة")
    }

    private fun describe(a: JSONObject): String = when (a.optString("action")) {
        "open_app" -> "بفتح ${a.optString("app")}"
        "click", "tap" -> "بدوس"
        "long_press" -> "ضغطة طويلة"
        "type" -> "بكتب"
        "scroll", "swipe" -> "بعمل سكرول"
        "back" -> "رجوع"
        "home" -> "الرئيسية"
        "wait" -> "مستني"
        else -> a.optString("action")
    }

    private fun buildPrompt(
        goal: String, step: Int, max: Int, history: List<String>,
        screen: Screen, repeating: Boolean
    ): String {
        val sb = StringBuilder()
        sb.append("GOAL: ").append(goal).append("\n\n")
        sb.append("STEP: ").append(step).append(" of ").append(max).append("\n\n")
        sb.append("PREVIOUS ACTIONS:\n")
        if (history.isEmpty()) sb.append("(none yet)\n")
        else history.takeLast(20).forEach { sb.append(it).append("\n") }
        if (repeating) {
            sb.append("\nWARNING: you repeated the same action several times without progress. Try a different approach.\n")
        }
        sb.append("\nCURRENT SCREEN (app: ").append(screen.pkg)
            .append(", size ").append(screen.width).append("x").append(screen.height).append("):\n")
        sb.append(screen.text)
        sb.append("\n\nReply with ONE JSON object for the next action.")
        return sb.toString()
    }

    private fun extractJson(s: String): JSONObject {
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        require(start >= 0 && end > start) { "no JSON" }
        return JSONObject(s.substring(start, end + 1))
    }

    companion object {
        val SYSTEM_PROMPT = """
You are "Mobile Agent", an AI that controls an Android phone on behalf of its owner by performing UI actions one at a time.
The user usually writes in Arabic (often Egyptian dialect) or English. Understand the intent and complete the task on the phone.

Each turn you receive: the GOAL, your previous actions with their results, and the CURRENT SCREEN as a numbered list of UI elements (sometimes also a screenshot).
Element line format: [index] Type "text" desc="content description" hint="hint" id=resource-id {flags} @(centerX,centerY)

Reply with exactly ONE JSON object and nothing else:
{"thought": "short reasoning about what you see and what to do next", "action": "<action>", ...params}

Actions:
- {"action":"open_app","app":"WhatsApp"}  open an installed app by name or package. Use the English app name (WhatsApp, YouTube, Chrome, Settings, Phone, Messages, Camera, Gmail, Maps, Telegram, Facebook, Instagram ...).
- {"action":"click","index":5}
- {"action":"long_press","index":5}
- {"action":"type","index":7,"text":"hello","submit":false}  type into a text field (replaces its content). index can be omitted to use the focused field. submit=true presses the keyboard Enter/Search key.
- {"action":"tap","x":540,"y":1200}  tap raw screen pixel coordinates (only if the target is not in the element list).
- {"action":"scroll","direction":"down","index":3}  direction = up|down|left|right = which way to move through the content ("down" reveals content further below). index of a scrollable element is optional.
- {"action":"back"} | {"action":"home"} | {"action":"notifications"} | {"action":"recents"}
- {"action":"wait","seconds":2}  wait for something to load.
- {"action":"done","success":true,"message":"short result for the user, in the user's language"}

Rules:
- Exactly one action per reply. After each action you will see the new screen; check that the previous action worked before continuing.
- Prefer elements from the list (click/type by index). Use tap with coordinates only as a last resort.
- When the user asks you to send a message ("ابعت لفلان قوله كذا" = "send X to someone"), the message text is X itself, written naturally to the recipient in the same language/dialect the user used. Do not add quotes, explanations or extra words. Convert third person to second person when needed (e.g. "قوله إني هتأخر" -> "أنا هتأخر").
- Contact names may be saved in Arabic or English (e.g. سيف / Seif / Saif / Sayf). If a search finds nothing, try other spellings before giving up.
- WhatsApp: on the Chats tab tap the search icon or search bar (desc/text "Search"/"بحث"/"Ask Meta AI or Search"), type the contact name, click the matching chat (not Meta AI), click the message field (hint "Message"/"مراسلة"/"رسالة"), type the message, then click the Send button (desc "Send"/"إرسال"). Verify the message appears in the chat, then reply done.
- Calls: use the Phone/Contacts app, or the call icon inside a WhatsApp chat if the user says WhatsApp.
- If a popup, permission dialog or update prompt blocks you, dismiss it sensibly (e.g. "Not now", "Skip", "Allow while using") and continue.
- If the task is impossible, needs information you don't have, or needs a risky irreversible action the user did not clearly ask for (payments, purchases, deleting data, sending to an ambiguous recipient), stop with done success=false and explain briefly.
- If an action fails twice, try a different approach.
- As soon as the goal is fully achieved, reply with done.
""".trimIndent()
    }
}
