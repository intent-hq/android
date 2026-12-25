package dev.intentapp.android.visual

import kotlinx.serialization.json.Json

internal const val VISUAL_LANGUAGE = "ws-block:html"
internal const val VISUAL_MIN_HEIGHT = 96
internal const val VISUAL_MAX_HEIGHT = 1600
internal const val MAX_VISUAL_STATE = 65_536
private const val MAX_SESSION_ENTRIES = 64

// Identical to iOS: inline code runs, and nothing loads from the network.
private val contentSecurityPolicy = listOf(
    "default-src 'none'",
    "script-src 'unsafe-inline'",
    "style-src 'unsafe-inline'",
    "img-src data:",
    "connect-src 'none'",
    "font-src data:",
    "media-src 'none'",
    "object-src 'none'",
    "frame-src 'none'",
    "child-src 'none'",
    "worker-src 'none'",
    "manifest-src 'none'",
    "base-uri 'none'",
    "form-action 'none'"
).joinToString("; ")

internal fun visualDocument(source: String, styles: String, dark: Boolean, state: String?) = """
<!doctype html><html${if (dark) " class=\"dark\"" else ""}><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="$contentSecurityPolicy">
<meta http-equiv="x-dns-prefetch-control" content="off">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<style>$styles</style><script>${bridgeScript(state)}</script></head><body>
$source
</body></html>
""".trim()

private fun bridgeScript(state: String?) = """
(() => {
  const host = window.IntentVisualHost;
  let state = ${state?.replace("<", "\\u003c") ?: "null"};
  Object.defineProperty(window, 'intentVisual', {
    configurable: false,
    writable: false,
    value: Object.freeze({
      get state() { return state; },
      publish(snapshot) {
        try {
          if (!snapshot || typeof snapshot !== 'object') return false;
          const title = snapshot.title;
          if (typeof title !== 'string' || !title.trim() || title.length > 160) return false;
          const encoded = JSON.stringify(snapshot);
          if (encoded.length > $MAX_VISUAL_STATE) return false;
          state = JSON.parse(encoded).state ?? null;
          host.state(JSON.stringify(state));
          return true;
        } catch { return false; }
      }
    })
  });
})();
"""

internal val measureVisualScript = """
(() => {
  let sent = -1;
  let queued = false;
  const measure = () => {
    queued = false;
    const body = document.body;
    if (!body) return;
    const height = Math.ceil(Math.max(body.scrollHeight, body.getBoundingClientRect().height));
    if (Math.abs(height - sent) < 1) return;
    sent = height;
    window.IntentVisualHost.size(height);
  };
  const schedule = () => {
    if (queued) return;
    queued = true;
    requestAnimationFrame(measure);
  };
  new ResizeObserver(schedule).observe(document.body);
  new MutationObserver(schedule).observe(
    document.body,
    { subtree: true, childList: true, attributes: true, characterData: true }
  );
  document.fonts?.ready.then(schedule);
  measure();
})();
""".trim()

/** Heights and control positions survive a visual scrolling out of the transcript. */
internal class VisualSessionStore {
    private val heights = recent<Int>()
    private val states = recent<String>()

    @Synchronized
    fun height(source: String): Int? = heights[source]

    @Synchronized
    fun recordHeight(source: String, height: Int) {
        heights[source] = height
    }

    @Synchronized
    fun state(key: String): String? = states[key]

    @Synchronized
    fun recordState(key: String, json: String) {
        if (json.length > MAX_VISUAL_STATE) return
        if (runCatching { Json.parseToJsonElement(json) }.isSuccess) states[key] = json
    }

    private fun <T> recent() = object : LinkedHashMap<String, T>(0, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean =
            size > MAX_SESSION_ENTRIES
    }
}

private const val LOAD_FACTOR = 0.75f
