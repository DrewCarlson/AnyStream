/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.ui.books

import android.animation.Animator
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PointF
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import anystream.presentation.books.EpubPages
import anystream.presentation.books.EpubView
import anystream.ui.util.isTelevision
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
internal actual fun epubContent(): EpubContent? {
    val packageManager = LocalContext.current.packageManager
    val hasWebView = remember(packageManager) { packageManager.hasWebView() }
    return if (hasWebView) { pages, modifier -> ChapterView(pages, modifier) } else null
}

/** It can be switched off, and boxes for TVs sometimes only claim to have one. */
private fun PackageManager.hasWebView(): Boolean {
    if (!hasSystemFeature(PackageManager.FEATURE_WEBVIEW)) return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
    return runCatching { WebView.getCurrentWebViewPackage() }.getOrNull() != null
}

/** Opens addresses that nothing else can open, only to say that nothing can. */
private const val STUB_PACKAGE = "com.android.tv.frameworkpackagestubs"

@Composable
internal actual fun hasOtherReaders(): Boolean {
    if (!isTelevision()) return true
    val packageManager = LocalContext.current.packageManager
    return remember(packageManager) {
        val browse = Intent(Intent.ACTION_VIEW, "https://example.org/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        packageManager.queryIntentActivities(browse, 0).any { it.activityInfo.packageName != STUB_PACKAGE }
    }
}

@Composable
private fun ChapterView(
    pages: EpubPages,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var lostViews by remember(pages) { mutableIntStateOf(0) }
    // A view without its process can't be used any more.
    key(pages, lostViews) {
        val view = remember {
            // It can't be created while the system updates it.
            runCatching { ChapterWebView(context, pages, onProcessGone = { lostViews++ }) }.getOrNull()
        }
        LaunchedEffect(view) {
            if (view == null) return@LaunchedEffect pages.onFailed(isGone = true)
            if (lostViews > 0) pages.onProcessGone()
            pages.showIn(view)
        }
        if (view != null) {
            AndroidView(
                factory = { view },
                modifier = modifier,
                onRelease = WebView::destroy,
                update = {
                    it.setBackgroundColor(
                        pages.style.theme.backgroundColor
                            .toArgb(),
                    )
                },
            )
        }
    }
}

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
private class ChapterWebView(
    context: Context,
    private val pages: EpubPages,
    onProcessGone: () -> Unit,
) : WebView(context),
    EpubView {
    override val fullHeight: Int get() = computeVerticalScrollRange()
    override val visibleHeight: Int get() = height
    override var scrollOffset: Int
        get() = scrollY
        set(value) {
            slide?.cancel()
            scrollTo(0, value)
        }
    override val fullWidth: Int get() = computeHorizontalScrollRange()
    override val visibleWidth: Int get() = width
    override var sideOffset: Int
        get() = scrollX
        set(value) {
            slide?.cancel()
            scrollTo(value, 0)
        }
    override var isSideways = false
    override val lineHeight: Int get() = (pages.style.lineHeight * resources.displayMetrics.density).roundToInt()
    private var slide: Animator? = null

    /** Where a finger that hasn't moved yet is. */
    private var touch: PointF? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minSwipe = 48 * resources.displayMetrics.density
    private val swipes = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                start: MotionEvent?,
                end: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                val distance = end.x - (start ?: return false).x
                val isSwipe = abs(distance) > minSwipe && abs(distance) > 2 * abs(end.y - start.y) && distance * velocityX > 0
                // Wide pictures and tables are moved instead.
                val canMove = !isSideways && canScrollHorizontally(if (distance < 0) 1 else -1)
                if (!isSwipe || end.pointerCount > 1 || canMove) return false
                pages.turn(isForward = distance < 0)
                return true
            }
        },
    )

    init {
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        // Otherwise the height of the window is 0 for the styles of the page.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        webViewClient = ChapterClient(pages, onProcessGone)
        if (context.packageManager.isTelevision) {
            // The keys of the remote control turn the pages, the view would go from link to link instead.
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        }
    }

    override fun load(url: String) = loadUrl(url)

    override fun slideTo(offset: Int) {
        slide?.cancel()
        // Takes no time when the user has turned off animations.
        slide = ObjectAnimator.ofInt(this, "scrollY", offset).apply { start() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            slide?.cancel()
            touch = PointF(event.x, event.y)
        }
        // The view would go on scrolling a little.
        val isUsed = swipes.onTouchEvent(event)
        if (isUsed && event.actionMasked == MotionEvent.ACTION_UP) event.action = MotionEvent.ACTION_CANCEL
        if (isSideways && !isUsed) {
            // Only whole pages are turned, but links can be pressed and text can be selected.
            val start = touch ?: return true
            if (event.actionMasked == MotionEvent.ACTION_MOVE && hypot(event.x - start.x, event.y - start.y) > touchSlop) {
                touch = null
                event.action = MotionEvent.ACTION_CANCEL
            }
        }
        return super.onTouchEvent(event)
    }
}

private class ChapterClient(
    private val pages: EpubPages,
    private val onProcessGone: () -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        pages.follow(request.url.toString(), isPressed = request.isForMainFrame && request.hasGesture())
        return true
    }

    /** Links inside of a page are followed without asking. */
    override fun doUpdateVisitedHistory(
        view: WebView,
        url: String,
        isReload: Boolean,
    ) = pages.onAnchor(url)

    override fun onPageFinished(
        view: WebView,
        url: String,
    ) {
        // The page before is still drawn at first.
        val callback = object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (pages.isRequested(url)) pages.onLoaded()
            }
        }
        view.postVisualStateCallback(0, callback)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) = onFailed(request)

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) = onFailed(request, isGone = errorResponse.statusCode == 404)

    private fun onFailed(
        request: WebResourceRequest,
        isGone: Boolean = false,
    ) {
        if (request.isForMainFrame && pages.isRequested(request.url.toString())) pages.onFailed(isGone)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail,
    ): Boolean {
        onProcessGone()
        // The app would be closed otherwise.
        return true
    }
}
