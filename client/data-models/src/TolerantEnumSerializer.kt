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
package anystream.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Reads values that only other versions know as null. */
internal abstract class TolerantEnumSerializer<T : Enum<T>>(
    private val entries: List<T>,
) : KSerializer<T?> {
    private val delegate = String.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: T?,
    ) = delegate.serialize(encoder, value?.name)

    override fun deserialize(decoder: Decoder): T? {
        val name = delegate.deserialize(decoder)
        return entries.firstOrNull { it.name == name }
    }
}

/** Leaves out values that only other versions know. */
internal abstract class TolerantEnumSetSerializer<T : Enum<T>>(
    private val entries: List<T>,
) : KSerializer<Set<T>> {
    private val delegate = SetSerializer(String.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: Set<T>,
    ) = delegate.serialize(encoder, value.mapTo(mutableSetOf()) { it.name })

    override fun deserialize(decoder: Decoder): Set<T> {
        val names = delegate.deserialize(decoder)
        return entries.filterTo(mutableSetOf()) { it.name in names }
    }
}

/** Like [TolerantEnumSetSerializer], in the order in which they were sent. */
internal abstract class TolerantEnumListSerializer<T : Enum<T>>(
    private val entries: List<T>,
) : KSerializer<List<T>> {
    private val delegate = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: List<T>,
    ) = delegate.serialize(encoder, value.map { it.name })

    override fun deserialize(decoder: Decoder): List<T> =
        delegate.deserialize(decoder).mapNotNull { name -> entries.firstOrNull { it.name == name } }
}
