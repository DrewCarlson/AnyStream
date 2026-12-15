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

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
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
import anystream.presentation.books.EpubPages
import anystream.presentation.books.EpubView
import anystream.ui.util.isTelevision

@Composable
internal actual fun epubContent(): EpubContent? {
    val packageManager = LocalContext.current.packageManager
    val hasWebView = remember(packageManager) { packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW) }
    if (!hasWebView || isTelevision()) return null
    return { pages, modifier -> ChapterView(pages, modifier) }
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
        val view = remember { ChapterWebView(context, pages, onProcessGone = { lostViews++ }) }
        LaunchedEffect(view) {
            if (lostViews > 0) pages.onProcessGone()
            pages.showIn(view)
        }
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

@SuppressLint("ViewConstructor")
private class ChapterWebView(
    context: Context,
    pages: EpubPages,
    onProcessGone: () -> Unit,
) : WebView(context),
    EpubView {
    override val fullHeight: Int get() = computeVerticalScrollRange()
    override val visibleHeight: Int get() = height
    override var scrollOffset: Int
        get() = scrollY
        set(value) = scrollTo(0, value)

    init {
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        webViewClient = ChapterClient(pages, onProcessGone)
    }

    override fun load(url: String) = loadUrl(url)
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
