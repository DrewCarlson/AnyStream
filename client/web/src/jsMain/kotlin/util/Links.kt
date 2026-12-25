/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.util

import anystream.client.together.TogetherClient.Companion.GROUP_PARAMETER
import anystream.client.together.parseGroupId
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.models.MetadataId
import anystream.routing.DeepLink
import anystream.routing.parseDeepLink
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import kotlin.js.Promise

/** Offers what the system has to share a link, or copies it. */
internal fun shareLink(
    title: String,
    url: String,
    toaster: Toaster,
) {
    val navigator = window.navigator.asDynamic()
    // Only exists with HTTPS.
    if (navigator.share != null) {
        val data = js("({})")
        data.title = title
        data.url = url
        // It also fails when the user closes it.
        navigator.share(data).unsafeCast<Promise<Unit>>().then(null) { error ->
            if (error.asDynamic().name != "AbortError") copyLink(url, toaster)
        }
    } else {
        copyLink(url, toaster)
    }
}

internal fun copyLink(
    url: String,
    toaster: Toaster,
) {
    if (copyText(url)) {
        toaster.show(
            "The link was copied",
            ToastLevel.Success,
        )
    } else {
        toaster.show("Couldn't copy the link", ToastLevel.Warning, url)
    }
}

/**
 * Servers without HTTPS don't get the newer clipboard API.
 *
 * @return whether it worked.
 */
internal fun copyText(text: String): Boolean {
    val focused = document.activeElement as? HTMLElement
    val field = document.createElement("input") as HTMLInputElement
    field.value = text
    field.readOnly = true
    field.style.position = "fixed"
    field.style.opacity = "0"
    document.body!!.appendChild(field)
    field.select()
    val isCopied = document.execCommand("copy")
    field.remove()
    focused?.focus()
    return isCopied
}

/** Opens a page of a title in the app, with the group that the address invites to. Null for other pages. */
internal fun findAppLink(address: String?): String? {
    val id = address?.substringBefore('?')?.takeIf { it.startsWith("/media/") }?.removePrefix("/media/") ?: return null
    val group = address.substringAfter('?', "").split('&').firstNotNullOfOrNull { parameter ->
        parameter.takeIf { it.startsWith("$GROUP_PARAMETER=") }?.substringAfter('=')
    }
    return DeepLink(MetadataId(id), window.location.origin, groupId = parseGroupId(group)).toUrl().takeIf { parseDeepLink(it) != null }
}
