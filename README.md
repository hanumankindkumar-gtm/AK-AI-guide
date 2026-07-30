# AK Guide — AI-Guided On-Screen Overlay Assistant

**AK Guide** is a native Android app that watches your screen via AccessibilityService and draws visual highlights/arrows telling you exactly where to tap next to complete a task — across **any app** on your device.

## How It Works

```
┌─────────────────────────────────────────────────────────────┐
│  User's Phone                                               │
│                                                              │
│  ┌──────────────┐    ┌──────────────┐    ┌──────────────┐   │
│  │   Main       │    │ Accessibility│    │   Overlay    │   │
│  │   Activity   │───▶│   Service    │───▶│   Service    │   │
│  │              │    │              │    │              │   │
│  │ Goal input   │    │ Reads screen │    │ Draws circle │   │
│  │ Start/Stop   │    │ node tree    │    │ + arrow      │   │
│  └──────────────┘    └──────┬───────┘    └──────┬───────┘   │
│                              │                    │           │
│                              │  Screen context    │           │
│                              ▼                    │           │
│                    ┌──────────────┐               │           │
│                    │  Hidden      │               │           │
│                    │  WebView     │               │           │
│                    │  (Puter.js)  │               │           │
│                    │              │               │           │
│                    │ Bridge to AI │               │           │
│                    └──────┬───────┘               │           │
│                           │                       │           │
└───────────────────────────┼───────────────────────┼───────────┘
                            │                       │
                            ▼                       │
                  ┌──────────────────┐               │
                  │  Puter.js Cloud  │               │
                  │  (Free AI API)   │               │
                  │                  │               │
                  │  Claude / GPT    │               │
                  │  No API key      │               │
                  └──────────────────┘               │
                            │                       │
                            └─── GuideStep JSON ────┘
                                  {instruction, target_x, target_y,
                                   target_bounds, done}
```

## Architecture

### 1. `GuideAccessibilityService.kt`
- Listens to `TYPE_WINDOW_STATE_CHANGED` and `TYPE_WINDOW_CONTENT_CHANGED` events
- Dumps the current screen's accessibility node tree into compact JSON
- Only includes nodes with text, contentDescription, or clickable + valid bounds
- Debounces rapid events (500ms) to avoid flooding the AI bridge

### 2. `OverlayService.kt`
- Foreground service that draws a transparent full-screen overlay
- Renders a **pulsing highlight circle** + **arrow** at target coordinates
- Shows instruction text label near the target
- `FLAG_NOT_TOUCHABLE` on the overlay (passes touches through to the app below)
- Only the dismiss/next buttons are touchable
- Manages the hidden WebView for the Puter.js bridge

### 3. `GuideApiClient.kt`
- Provider-agnostic AI bridge interface
- Supports two modes:
  - **WebView Bridge (Puter.js)**: Default, no API key needed
  - **Direct HTTP**: Swap in when you have a real API endpoint
- Parses AI response into `GuideStep` data class
- Handles markdown code fences and extra text in responses

### 4. `bridge.html` (Hosted on Puter.js)
- Puter.js bridge page that handles the actual AI API call
- Uses Puter's free AI API (Claude, GPT, etc.) with user's free Puter account
- No API keys needed in the app — Puter handles auth
- Loaded in a hidden WebView in the app
- Can also be loaded in a browser for testing

### 5. `MainActivity.kt`
- Simple UI: goal input, Start/Stop buttons, permission warnings
- Checks and requests overlay + accessibility permissions
- Shows current step instruction in a card
- Persistent notification with current step

## Setup

### 1. Deploy the Bridge

Host `bridge.html` on Puter.js free static hosting:

```bash
# Install Puter CLI (optional)
npm install -g puter

# Or use the web interface at https://puter.com
# Upload bridge.html to your Puter site
```

Or deploy to GitHub Pages, Netlify, Vercel, etc. — any HTTPS host works.

### 2. Configure the App

Edit `ApiConfig.kt` and set your bridge URL:

```kotlin
object ApiConfig {
    const val BRIDGE_URL = "https://your-subdomain.puter.site/bridge.html"
}
```

### 3. Build

```bash
./gradlew assembleDebug
```

The debug APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

### 4. Install & Run

1. Install the APK on your Android device
2. Open the app and enter your goal (e.g., "Turn on airplane mode")
3. Tap **Start Guide**
4. Grant **Overlay** permission when prompted
5. Grant **Accessibility** permission when prompted
6. The guide will start highlighting where to tap!

### 5. GitHub Actions (Automatic Build)

Push to the repo and GitHub Actions will build the APK automatically.
Download the artifact from the Actions tab.

## Permissions

| Permission | Purpose |
|---|---|
| `SYSTEM_ALERT_WINDOW` | Draw overlay highlights on top of any app |
| `BIND_ACCESSIBILITY_SERVICE` | Read screen content (node tree) |
| `INTERNET` | Communicate with the AI bridge |
| `FOREGROUND_SERVICE` | Keep the overlay running |
| `POST_NOTIFICATIONS` | Show step notification (Android 13+) |

## Data Classes

```kotlin
data class GuideStep(
    val instruction: String,   // "Tap the Wi-Fi icon"
    val targetX: Int,          // 540
    val targetY: Int,          // 1200
    val targetBounds: List<Int>, // [480, 1150, 600, 1250]
    val done: Boolean           // false
)

data class ScreenNode(
    val text: String,
    val contentDescription: String,
    val className: String,
    val clickable: Boolean,
    val bounds: List<Int>,     // [left, top, right, bottom]
    val packageName: String
)
```

## Switching to Direct API

When you have a real API endpoint (e.g., Claude API):

1. Edit `GuideApiClient.kt` — set `USE_DIRECT_HTTP = true`
2. Edit `ApiConfig.kt` — set `BRIDGE_URL` to your API endpoint
3. The `getNextStep()` method will use direct HTTP POST instead of the WebView bridge

## Project Structure

```
AK-AI-guide/
├── .github/workflows/build.yml          # GitHub Actions CI
├── app/
│   ├── build.gradle                      # App build config
│   ├── proguard-rules.pro               # ProGuard rules
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/
│       │   └── bridge.html              # Puter.js bridge page
│       ├── java/com/akguide/app/
│       │   ├── MainActivity.kt           # Main UI
│       │   ├── GuideAccessibilityService.kt
│       │   ├── OverlayService.kt         # Overlay + WebView bridge
│       │   ├── GuideApiClient.kt         # Provider-agnostic AI client
│       │   ├── ApiConfig.kt              # Bridge URL config
│       │   └── GuideStep.kt              # Data classes
│       └── res/
│           ├── layout/activity_main.xml
│           ├── values/strings.xml
│           ├── values/colors.xml
│           ├── values/themes.xml
│           ├── xml/accessibility_service_config.xml
│           └── drawable/                 # Icons & shapes
├── build.gradle                          # Root build config
├── settings.gradle
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
├── gradlew / gradlew.bat
├── ApiConfig.kt.template                 # Template for ApiConfig
└── README.md
```

## License

MIT
