/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.presentation.settings.things

import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SiteAccess
import anystream.models.api.SiteCredential
import anystream.models.api.SiteRoute
import anystream.models.api.SiteSignIn
import anystream.presentation.server.siteCategoriesText
import anystream.presentation.server.text
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import io.ktor.http.parseUrl

internal const val SITE_ADDRESS = "address"
internal const val SITE_OTHER_ADDRESS = "other-address"
internal const val SITE_SIGN_IN = "sign-in"
internal const val SITE_USER_AGENT = "user-agent"
internal const val NOT_ENCRYPTED = "not-encrypted"
internal const val SITE_NAME = "name"

/** The value of [SITE_ADDRESS] for one that isn't known. */
internal const val SITE_OTHER = "other"

internal const val NEWER_APP = "This version of the app can't sign in there yet. Update it first."
internal const val NOT_ENCRYPTED_TEXT =
    "This address doesn't use https, so others on the way to the site could read what you sign in with."

/** What a person is told before a site is saved, and can want anyway. */
internal enum class SiteWarning { NOT_ENCRYPTED, TEST_FAILED }

private const val SITE_NAME_LENGTH_MAX = 64
private const val USER_AGENT_LENGTH_MAX = 512
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)
private val COOKIES = Regex("\\s*[^=;\\s]+=[^;]+(;.*)?")

internal val String.host: String get() = parseUrl(this)?.host?.removePrefix("www.") ?: this

internal val String.siteOrigin: String? get() = parseUrl(trim())?.let { "${it.protocol.name}://${it.host.lowercase()}:${it.port}" }

internal val String.isEncrypted: Boolean get() = !trim().startsWith("http://", ignoreCase = true)

/** Of the field in a form. The API key has the one that it had when there was nothing else. */
internal val SiteCredential.id: String
    get() = when (this) {
        SiteCredential.API_KEY -> "key"
        SiteCredential.CSRF_TOKEN -> "csrf-token"
        else -> name.lowercase()
    }

/** Shown as it's typed in the form of a new site. The code is worthless a moment later. */
internal val SiteCredential.isTyped: Boolean get() = this == SiteCredential.USERNAME || this == SiteCredential.PIN

private val SiteCredential.label: String
    get() = when (this) {
        SiteCredential.API_KEY -> "API key"
        SiteCredential.PASSKEY -> "Passkey"
        SiteCredential.COOKIES -> "Cookies"
        SiteCredential.USERNAME -> "Username"
        SiteCredential.PASSWORD -> "Password"
        SiteCredential.PIN -> "Two-factor code"
        SiteCredential.CSRF_TOKEN -> "CSRF token"
    }

/** In the middle of a sentence, like "username". */
private val SiteCredential.word: String
    get() = if (this == SiteCredential.API_KEY || this == SiteCredential.CSRF_TOKEN) label else label.lowercase()

private fun SiteCredential.help(
    site: String,
    isOptional: Boolean,
): String? {
    val text = when (this) {
        SiteCredential.API_KEY -> {
            "You find it in your $site account."
        }

        SiteCredential.PASSKEY -> {
            "The personal key of your downloads. You find it in your profile at $site, where it can also be called PID."
        }

        SiteCredential.COOKIES -> {
            "Copy them from a browser where you're signed in to $site, like \"uid=123; pass=abc\"."
        }

        SiteCredential.USERNAME -> {
            "On some sites it's your email address.".takeUnless { isOptional }
        }

        SiteCredential.PASSWORD -> {
            null
        }

        SiteCredential.PIN -> {
            "The current code of your authenticator app. It's only valid for a moment, so enter it last."
        }

        SiteCredential.CSRF_TOKEN -> {
            "The value of \"csrf-token\" in the source of a page of $site, from the same browser as the cookies."
        }
    }
    val exception = when {
        !isOptional -> null
        this == SiteCredential.PIN -> "Leave it empty if your account doesn't ask for one."
        else -> "Only needed if $site asks for it."
    }
    return listOfNotNull(text, exception).joinToString(" ").ifEmpty { null }
}

/** Null when this version doesn't know one of the fields. The code that is only valid for a moment is the last one. */
internal val SiteSignIn.known: List<SiteCredential>?
    get() = fields.toCredentials().takeIf { it.size == fields.distinct().size }

internal fun List<String>.toCredentials(): List<SiteCredential> =
    SiteCredential.entries
        .filter { it.name in this }
        .sortedBy {
            when (it) {
                SiteCredential.USERNAME -> 0
                SiteCredential.PASSWORD -> 1
                SiteCredential.PIN -> 3
                else -> 2
            }
        }

/** The ways to sign in that this version can offer. A single one without fields when the site doesn't need any. */
internal val SiteRoute.knownSignIns: List<List<SiteCredential>>
    get() = if (signIns.isEmpty()) listOf(emptyList()) else signIns.mapNotNull { it.known }.distinct()

/** Why it can't be added, null when it can. */
internal val SiteRoute.obstacle: String? get() = problem ?: NEWER_APP.takeIf { knownSignIns.isEmpty() }

internal val SiteRoute.needsAccount: Boolean
    get() = if (signIns.isEmpty()) access == SiteAccess.PRIVATE.name else signIns.none { it.fields.isEmpty() }

/** Like "Username, password and two-factor code". */
internal fun signInText(fields: List<SiteCredential>): String =
    if (fields.isEmpty()) "Without an account" else fields.joinWords("and").replaceFirstChar(Char::titlecaseChar)

private fun List<SiteCredential>.joinWords(last: String): String {
    val words = map { it.word }
    return if (words.size < 2) words.joinToString() else "${words.dropLast(1).joinToString()} $last ${words.last()}"
}

/** Like "Needs an account: API key, or username and password". */
internal val SiteRoute.accountText: String
    get() {
        val known = knownSignIns.filter { it.isNotEmpty() }
        val ways = known.joinToString(", or ") { it.joinWords("and") }
        return when {
            !needsAccount -> if (known.isEmpty()) "No account needed" else "Works without an account"
            ways.isEmpty() -> "Needs an account"
            else -> "Needs an account: $ways"
        }
    }

/** Like "Torrents · Movies, shows". */
internal fun siteContentText(
    protocol: DownloadProtocol?,
    categories: List<String>,
): String? =
    listOfNotNull(
        when (protocol) {
            DownloadProtocol.TORRENT -> "Torrents"
            DownloadProtocol.USENET -> "Usenet"
            null -> null
        },
        siteCategoriesText(categories),
    ).joinToString(" · ").ifEmpty { null }

/**
 * One of the values to sign in with. They're all secret once they're saved.
 *
 * @param site its own name, not the one that a person gave the account.
 * @param isNew whether nothing is saved yet, so that a name can be shown as it's typed.
 * @param isNeeded whether it can't be empty with the present answers.
 */
internal fun credentialField(
    credential: SiteCredential,
    site: String,
    isOptional: Boolean,
    isNew: Boolean = false,
    isShown: ((all: Map<String, List<String>>) -> Boolean)? = null,
    isNeeded: (all: Map<String, List<String>>) -> Boolean = { !isOptional },
): FormField {
    return FormField(
        field = SettingField(
            id = credential.id,
            type = if (isNew && credential.isTyped) SettingFieldType.TEXT else SettingFieldType.SECRET,
            title = credential.label,
            help = credential.help(site, isOptional),
        ),
        kind = if (credential == SiteCredential.USERNAME) FieldKind.USERNAME else FieldKind.TEXT,
        isRequired = !isOptional && isNew,
        requiredText = "Enter the ${credential.word}.",
        isShown = isShown,
        keepsSpaces = credential == SiteCredential.PASSWORD,
    ) { value, all ->
        when {
            value.isEmpty() -> {
                "Enter the ${credential.word}.".takeIf { isNeeded(all) }
            }

            credential == SiteCredential.COOKIES && !COOKIES.matches(value) -> {
                "Enter them like \"name=value; other=value\"."
            }

            else -> {
                null
            }
        }
    }
}

/** Only makes sense together with the cookies. */
internal fun userAgentField(isShown: ((all: Map<String, List<String>>) -> Boolean)? = null) =
    FormField(
        SettingField(
            id = SITE_USER_AGENT,
            type = SettingFieldType.TEXT,
            title = "User agent",
            help = "Of the browser that the cookies are from. Some sites only accept both together. You find it by searching the web " +
                "for \"my user agent\" in that browser.",
        ),
        maxLength = USER_AGENT_LENGTH_MAX,
        isShown = isShown,
    )

/** @param id of the choice, as each connection of a site has other addresses. */
internal fun addressFields(
    addresses: List<String>,
    id: String = SITE_ADDRESS,
    otherId: String = SITE_OTHER_ADDRESS,
): List<FormField> {
    val hasChoice = addresses.isNotEmpty()
    val choice = choiceField(
        id = id,
        title = "Address",
        options = addresses.map { SettingOption(it, addressText(it, addresses)) } + SettingOption(SITE_OTHER, "Other address"),
    )
    val other = FormField(
        SettingField(
            id = otherId,
            type = SettingFieldType.TEXT,
            title = if (hasChoice) "Other address" else "Address",
            help = if (hasChoice) "Such as a mirror of the site." else null,
            shownIf = SettingCondition(id, SITE_OTHER).takeIf { hasChoice },
        ),
        kind = FieldKind.URL,
        isRequired = true,
        requiredText = "Enter an address.",
    ) { value, _ -> if (WEB_ADDRESS.matches(value)) null else "Enter an address that starts with http:// or https://" }
    return listOfNotNull(choice.takeIf { hasChoice }, other)
}

/** Its host, and more only where that isn't enough. */
private fun addressText(
    address: String,
    all: List<String>,
): String =
    when {
        all.count { it.host == address.host } > 1 -> address.removeSuffix("/")
        address.isEncrypted -> address.host
        else -> "${address.host} (not encrypted)"
    }

/** A line that only says something. */
internal fun notEncryptedField(isShown: ((all: Map<String, List<String>>) -> Boolean)? = null) =
    FormField(SettingField(NOT_ENCRYPTED, SettingFieldType.INFO, "Not encrypted"), isShown = isShown)

/** @param usual the name without an own one, null when nobody knows it. */
internal fun siteNameField(usual: String?) =
    FormField(
        SettingField(
            id = SITE_NAME,
            type = SettingFieldType.TEXT,
            title = "Name",
            help = "Your own name for it, for example to tell two accounts apart.",
            example = usual,
        ),
        maxLength = SITE_NAME_LENGTH_MAX,
    )

/** @param used what was sent to sign in. */
internal fun ProviderProblem?.siteText(used: List<SiteCredential>): String =
    if (this == ProviderProblem.LOGIN_REFUSED && used.isNotEmpty()) "The site refused the ${used.joinWords("or")}" else text

internal fun ReleaseProviderCheck.toResult(
    name: String,
    used: List<SiteCredential>,
): SettingActionResult =
    when {
        !isWorking -> failed("${problem.siteText(used)}.")
        resultCount == 0 -> SettingActionResult(isSuccessful = true, "$name answers, but the test search found nothing.")
        else -> SettingActionResult(isSuccessful = true, "$name works.")
    }
