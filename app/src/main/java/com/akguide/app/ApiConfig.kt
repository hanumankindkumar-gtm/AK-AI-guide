package com.akguide.app

/**
 * Configuration for the AI bridge endpoint.
 *
 * This file should be gitignored and filled in locally.
 * The bridge URL points to a hosted Puter.js page that handles
 * the actual AI API call (no API keys needed in the app).
 *
 * To set up the bridge:
 *   1. Deploy bridge.html to Puter.js free static hosting
 *      (or GitHub Pages / any HTTPS host)
 *   2. Set BRIDGE_URL below to the hosted URL
 *   3. Sign into your free Puter account once in the browser
 *      to authenticate the AI calls
 */
object ApiConfig {
    /**
     * URL of the hosted bridge.html page.
     * Replace with your actual hosted URL after deploying bridge.html.
     */
    const val BRIDGE_URL = "https://your-subdomain.puter.site/bridge.html"

    /**
     * AI model to use via Puter.js.
     * Can be changed to any model supported by Puter.ai.
     */
    const val AI_MODEL = "claude-sonnet-4-6"

    /**
     * Maximum number of history steps to include in requests.
     */
    const val MAX_HISTORY_STEPS = 10

    /**
     * Delay in ms between accessibility event processing.
     */
    const val EVENT_DEBOUNCE_MS = 500L

    /**
     * Timeout in ms for AI bridge responses.
     */
    const val BRIDGE_TIMEOUT_MS = 30000L

    /**
     * Puter.js session token for auto-authentication.
     * The app injects this into the WebView so the bridge
     * can call puter.ai.chat() without prompting for sign-in.
     *
     * Keep this out of version control (gitignore ApiConfig.kt).
     */
    const val PUTER_AUTH_TOKEN = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCIsImtpZCI6InYyIn0.eyJ0IjoidCIsInYiOiIyIiwidG9rZW5fdWlkIjoiZjNkNWNhMmUtNDc2Zi00ZjIyLWFjOTYtODJkYWRjMjQ2ZDdmIiwidXUiOiJjS1FEc0V4c1RjQzZiaHR3czF0eUhnPT0iLCJzdSI6IlVxMC9mWkh4U3U2UWQ3QU90VEdaZVE9PSIsImFpIjoiY0tRRHNFeHNUY0M2Ymh0d3MxdHlIZz09IiwiZnVsbF9hY2Nlc3MiOnRydWUsImlhdCI6MTc4NTQzMjI1NiwiZXhwIjoxNzg4MDI0MjU2fQ.bjeH-MqrDijAUZarpTn4bv1KrBHTjBjqLAtrcipeRU0"
}
