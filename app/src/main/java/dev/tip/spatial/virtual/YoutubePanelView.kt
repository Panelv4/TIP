package dev.tip.spatial.virtual

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * YouTube playback inside TIP's virtual screen panel: a WebView showing the
 * `youtube-nocookie` embed for a video URL/ID, or YouTube's search-list embed for a
 * spoken title query. If the search embed is rejected by the served page, the panel
 * falls back to YouTube mobile search results inside the same WebView — playback stays
 * in-TIP either way; the real YouTube app is never launched.
 */
@SuppressLint("SetJavaScriptEnabled")
class YoutubePanelView(context: Context, onClose: () -> Unit) : LinearLayout(context) {

    private val webView = WebView(context)
    private var fallbackUrl: String? = null
    private var fallbackUsed = false
    private var loadedSource: String? = null

    init {
        orientation = VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
        background = roundedBackground(0xE61B2B38.toInt(), 0xFF8C3E3E.toInt())

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "YouTube"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(context).apply {
            text = "✕"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBackground(0xFF243B4D.toInt(), 0xFF35536B.toInt())
            setOnClickListener { onClose() }
        })
        addView(header)

        webView.apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    val fallback = fallbackUrl
                    if (!fallbackUsed && fallback != null && request?.isForMainFrame == true) {
                        fallbackUsed = true
                        view?.loadUrl(fallback)
                    }
                }
            }
        }
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(0, dp(6), 0, 0) })
    }

    /** Loads [source] (query, URL, or video id). No-op when the same source is already loaded. */
    fun loadSource(source: String?) {
        val key = source?.trim().orEmpty()
        if (key == loadedSource) return
        loadedSource = key
        fallbackUsed = false
        val resolved = resolve(source)
        fallbackUrl = resolved.second
        webView.loadUrl(resolved.first)
    }

    fun pausePlayback() = webView.onPause()

    fun resumePlayback() = webView.onResume()

    fun destroyView() {
        webView.onPause()
        webView.destroy()
    }

    private fun resolve(source: String?): Pair<String, String?> {
        val text = source?.trim().orEmpty()
        if (text.isEmpty()) return "https://m.youtube.com/" to null
        val videoId = extractVideoId(text)
        if (videoId != null) {
            return "https://www.youtube-nocookie.com/embed/$videoId?autoplay=1&rel=0&modestbranding=1" to null
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            return text to null
        }
        val encoded = Uri.encode(text)
        return "https://www.youtube-nocookie.com/embed?listType=search&list=$encoded" to
            "https://m.youtube.com/results?search_query=$encoded"
    }

    private fun extractVideoId(text: String): String? {
        if (VIDEO_ID_REGEX.matches(text)) return text
        WATCH_REGEX.find(text)?.let { return it.groupValues[1] }
        SHORT_REGEX.find(text)?.let { return it.groupValues[1] }
        return null
    }

    private fun roundedBackground(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")
        val WATCH_REGEX = Regex("[?&]v=([A-Za-z0-9_-]{11})")
        val SHORT_REGEX = Regex("(?:youtu\\.be/|/(?:shorts|embed)/)([A-Za-z0-9_-]{11})")
    }
}
