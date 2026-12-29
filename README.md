# 🤖 Mobile Agent

An AI agent for Android: tell it what to do on your phone, by typing or by voice, and it does it.

> «ابعت رسالة لسيف على واتساب قوله أنا جاي في الطريق»
> The app opens WhatsApp → searches for Seif → opens his chat → types "أنا جاي في الطريق" → hits Send.

## How it works
1. **Accessibility Service**: reads the elements on the screen (buttons, text, input fields) and can tap, type, scroll, go back, and open apps.
2. **The AI model** (Gemini or anything OpenAI-compatible): at each step it gets the goal + what's on screen (plus a screenshot if you want) and decides the next action as JSON.
3. A loop of *look → think → act* until the task is done. A small bar at the top of the screen shows progress and has a **Stop** button.

## Installation
1. Download `MobileAgent.apk` from [Releases](../../releases/latest) on your phone and install it (allow "Install unknown apps" for your browser).
2. Open the app and paste an **API key**:
   - Gemini (has a free tier): https://aistudio.google.com/apikey — the default model is `gemini-flash-latest`.
   - Or OpenAI / OpenRouter / Groq: pick "OpenAI-compatible" and set the Base URL and model.
3. Tap **Enable Accessibility Service** → Installed apps → Mobile Agent → On.
   - ⚠️ On Android 13+, if the toggle is greyed out ("Restricted setting"):
     Settings › Apps › Mobile Agent › ⋮ (top right) › **Allow restricted settings**, then go back and turn it on.
4. Type a command (or tap 🎤) and tap **Run**.

### Voice from anywhere
Pull down the Quick Settings shade → ✏️ Edit → drag the **Agent 🎤** tile in. Tap it from anywhere and say your command.

## Example commands
- ابعت رسالة لسيف على واتساب قوله أنا هتأخر نص ساعة
- افتح يوتيوب ودور على سورة الكهف بصوت مشاري العفاسي
- شغّل الواي فاي
- افتح الخرايط ودور على أقرب صيدلية

## Privacy
What's on screen (and the screenshot, if enabled) is sent to the AI provider you chose, **only while a task is running**. Your API key stays on your phone.

## Build
The APK is built automatically by GitHub Actions on every push (`.github/workflows/build.yml`).
To build locally: Android Studio, or `gradle assembleDebug` (JDK 17 + Android SDK 34).
