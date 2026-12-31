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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import anystream.presentation.books.EpubPages
import anystream.presentation.books.EpubView
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLRequest
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIColor
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UISwipeGestureRecognizer
import platform.UIKit.UISwipeGestureRecognizerDirectionLeft
import platform.UIKit.UISwipeGestureRecognizerDirectionRight
import platform.UIKit.UIView
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKSnapshotConfiguration
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebpagePreferences
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import kotlin.math.roundToInt

@Composable
internal actual fun epubContent(): EpubContent? = { pages, modifier -> ChapterView(pages, modifier) }

@Composable
internal actual fun hasOtherReaders(): Boolean = true

@Composable
private fun ChapterView(
    pages: EpubPages,
    modifier: Modifier = Modifier,
) {
    key(pages) {
        val view = remember { ChapterWebView(pages) }
        LaunchedEffect(view) { pages.showIn(view) }
        UIKitView(
            factory = { view.webView },
            modifier = modifier,
            update = { it.setColors(pages.style.theme.backgroundColor) },
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                isNativeAccessibilityEnabled = true,
            ),
        )
    }
}

private fun WKWebView.setColors(color: Color) {
    val background = UIColor(red = color.red.toDouble(), green = color.green.toDouble(), blue = color.blue.toDouble(), alpha = 1.0)
    opaque = false
    backgroundColor = background
    scrollView.backgroundColor = background
}

private class ChapterWebView(
    pages: EpubPages,
) : EpubView {
    /** The view doesn't keep it. */
    private val delegate = ChapterDelegate(pages)

    /** The recognizers don't keep it either. */
    private val swipes = SwipeTarget(pages)
    val webView = WKWebView(
        frame = CGRectMake(0.0, 0.0, 0.0, 0.0),
        configuration = WKWebViewConfiguration().apply {
            defaultWebpagePreferences = WKWebpagePreferences().apply { allowsContentJavaScript = false }
            websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
        },
    ).apply {
        navigationDelegate = delegate
        allowsLinkPreview = false
        // Taps on the header above would count too, and lose the place.
        scrollView.scrollsToTop = false
        swipes.addTo(this)
    }

    override val fullHeight: Int get() = webView.scrollView.contentSize.useContents { height.toInt() }
    override val visibleHeight: Int get() = webView.bounds.useContents { size.height.toInt() }
    override var scrollOffset: Int
        get() = webView.scrollView.contentOffset.useContents { y.toInt() }
        set(value) = webView.scrollView.setContentOffset(CGPointMake(0.0, value.toDouble()), animated = false)

    /** Of whole pages, because the view leaves out the margin after the last one. */
    override val fullWidth: Int
        get() {
            val width = webView.scrollView.contentSize.useContents { width }
            val page = webView.bounds.useContents { size.width } / 2
            return if (page > 0) ((width / page).roundToInt() * page).roundToInt() else width.toInt()
        }
    override val visibleWidth: Int get() = webView.bounds.useContents { size.width.toInt() }
    override var sideOffset: Int
        get() = webView.scrollView.contentOffset.useContents { x.toInt() }
        set(value) = webView.scrollView.setContentOffset(CGPointMake(value.toDouble(), 0.0), animated = false)

    /** Then only whole pages are turned. */
    override var isSideways: Boolean
        get() = !webView.scrollView.scrollEnabled
        set(value) {
            webView.scrollView.scrollEnabled = !value
        }

    override fun slideTo(offset: Int) =
        webView.scrollView.setContentOffset(CGPointMake(0.0, offset.toDouble()), animated = !UIAccessibilityIsReduceMotionEnabled())

    override fun load(url: String) {
        val address = NSURL.URLWithString(url) ?: return
        delegate.requested = webView.loadRequest(NSURLRequest.requestWithURL(address))
    }
}

@OptIn(BetaInteropApi::class)
private class SwipeTarget(
    private val pages: EpubPages,
) : NSObject(),
    UIGestureRecognizerDelegateProtocol {
    fun addTo(view: UIView) {
        fun add(
            direction: ULong,
            action: String,
        ) = view.addGestureRecognizer(
            UISwipeGestureRecognizer(target = this, action = NSSelectorFromString(action)).also {
                it.direction = direction
                it.delegate = this
            },
        )
        add(UISwipeGestureRecognizerDirectionLeft, "turnForward")
        add(UISwipeGestureRecognizerDirectionRight, "turnBack")
    }

    @ObjCAction
    fun turnForward() = pages.turn(isForward = true)

    @ObjCAction
    fun turnBack() = pages.turn(isForward = false)

    /** The view scrolls with one of its own. */
    override fun gestureRecognizer(
        gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWithGestureRecognizer: UIGestureRecognizer,
    ): Boolean = true
}

private class ChapterDelegate(
    private val pages: EpubPages,
) : NSObject(),
    WKNavigationDelegateProtocol {
    /** The others were replaced before they were finished. */
    var requested: WKNavigation? = null

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val url = decidePolicyForNavigationAction.request.URL
            ?.absoluteString
            .orEmpty()
        val isPressed = decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated
        val policy = if (!isPressed && pages.isInBook(url)) {
            WKNavigationActionPolicy.WKNavigationActionPolicyAllow
        } else {
            WKNavigationActionPolicy.WKNavigationActionPolicyCancel
        }
        decisionHandler(policy)
        pages.follow(url, isPressed)
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationResponse: WKNavigationResponse,
        decisionHandler: (WKNavigationResponsePolicy) -> Unit,
    ) {
        val status = (decidePolicyForNavigationResponse.response as? NSHTTPURLResponse)?.statusCode ?: 200L
        if (status < 400) return decisionHandler(WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow)
        decisionHandler(WKNavigationResponsePolicy.WKNavigationResponsePolicyCancel)
        val url = decidePolicyForNavigationResponse.response.URL
            ?.absoluteString
            .orEmpty()
        if (pages.isRequested(url)) pages.onFailed(isGone = status == 404L)
    }

    override fun webView(
        webView: WKWebView,
        didFinishNavigation: WKNavigation?,
    ) {
        if (didFinishNavigation != requested) return
        // Until the text is drawn, the view has the size of the previous one, and then it goes back to the beginning.
        val pixel = WKSnapshotConfiguration().apply { rect = CGRectMake(0.0, 0.0, 1.0, 1.0) }
        webView.takeSnapshotWithConfiguration(pixel) { _, _ ->
            if (didFinishNavigation == requested) pages.onLoaded()
        }
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailNavigation: WKNavigation?,
        withError: NSError,
    ) = onFailed(didFailNavigation, withError)

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailProvisionalNavigation: WKNavigation?,
        withError: NSError,
    ) = onFailed(didFailProvisionalNavigation, withError)

    override fun webViewWebContentProcessDidTerminate(webView: WKWebView) = pages.onProcessGone()

    private fun onFailed(
        navigation: WKNavigation?,
        error: NSError,
    ) {
        if (navigation == requested && error.code != NSURLErrorCancelled) pages.onFailed()
    }
}
