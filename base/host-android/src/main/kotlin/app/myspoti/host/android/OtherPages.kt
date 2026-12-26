package app.myspoti.host.android

import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's other web pages (Spotify's account, an extension's sign-in or own page). Android runs them
 * in the same renderer process as the player's page: while one is open ([any]) that process is not
 * ended when the player's page goes to sleep.
 */
object OtherPages {
    private val open = AtomicInteger()
    val any: Boolean get() = open.get() > 0

    /** Counts [view] for as long as it is in a window (behind another app too). */
    fun watch(view: WebView) = view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { open.incrementAndGet() }
        override fun onViewDetachedFromWindow(v: View) { open.updateAndGet { (it - 1).coerceAtLeast(0) } }
    })

    /** A page whose renderer died is only blank: left to WebViewClient, Android ends the whole app, music and all. */
    open class Client : WebViewClient() {
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Logbook.log("an open page lost its renderer (crashed=${detail.didCrash()})")
            onGone()
            return true
        }

        /** The page cannot be used any more: close it. */
        protected open fun onGone() {}
    }
}
