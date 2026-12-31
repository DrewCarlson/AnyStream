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
package anystream.presentation.settings.pages

import anystream.models.UserPublic
import anystream.models.api.SettingField
import anystream.models.api.SettingOption
import anystream.presentation.server.FileNamePlaceholders

/** What a text field is for. Clients choose the keyboard by it. */
enum class FieldKind {
    TEXT,
    USERNAME,
    URL,

    /** In another computer. Folders of the server are chosen with [SettingControl.Folder]. */
    PATH,

    /** Digits, which nobody next to the user should see. */
    PIN,
}

/** A field of a form that the server doesn't describe. */
open class FormField(
    val field: SettingField,
    val kind: FieldKind = FieldKind.TEXT,
    /** A secret that is saved is enough. */
    val isRequired: Boolean = false,
    /** What is wrong when a required one is empty. */
    val requiredText: String = "This can't be empty.",
    val maxLength: Int? = null,
    /** By option, shown below its name. */
    val examples: Map<String, String> = emptyMap(),
    /** By option, who it stands for. */
    val people: Map<String, UserPublic> = emptyMap(),
    /**
     * For what [SettingField.shownIf] can't say. Gets the same as [check]. What was entered in a hidden field is neither checked nor
     * saved. Null when it's always shown.
     */
    val isShown: ((all: Map<String, List<String>>) -> Boolean)? = null,
    /** Whether spaces at its ends are a part of it, like in a password. */
    val keepsSpaces: Boolean = false,
    /**
     * What is wrong, after the checks of the field's type. Runs each time that the form is saved, also when this field wasn't
     * changed. Gets what is in all fields, without secrets that are saved. Fields with several values have them only there.
     */
    val check: (value: String, all: Map<String, List<String>>) -> String? = { _, _ -> null },
)

/** One of the colors that are the options of the [field], a choice. */
class ColorField(
    field: SettingField,
) : FormField(field)

/** How files are named. The [field] is a text. */
class FileNameField(
    field: SettingField,
    val placeholders: List<FileNamePlaceholders>,
    /** Patterns to start with. */
    val presets: List<SettingOption> = emptyList(),
    /** What the present pattern makes, which only the server knows. */
    val example: String? = null,
    /** What the server says about the present pattern. It can still be saved, as the server checks it again. */
    val error: String? = null,
    isRequired: Boolean = true,
) : FormField(field, isRequired = isRequired, requiredText = "Enter a name.")
