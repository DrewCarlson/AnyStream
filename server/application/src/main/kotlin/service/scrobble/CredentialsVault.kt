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
package anystream.service.scrobble

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

private const val CIPHER = "AES/GCM/NoPadding"
private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BITS = 128

/** Encrypts what the server signs in with elsewhere. The key is in a file next to the pictures, so backups don't have it. */
@SingleIn(ServerScope::class)
@Inject
class CredentialsVault(
    @param:Named(DATA_PATH)
    private val dataPath: Path,
) {
    private val key by lazy { SecretKeySpec(readKey(), "AES") }

    fun encrypt(text: String): String {
        val nonce = secureRandom.nextBytes(NONCE_BYTES)
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce)) }
        return Base64.encode(nonce + cipher.doFinal(text.encodeToByteArray()))
    }

    /** Null when it was encrypted with another key, like in a backup from another server. */
    fun decrypt(text: String): String? =
        try {
            val bytes = Base64.decode(text)
            val nonce = GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES)
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key, nonce) }
            cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES).decodeToString()
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun readKey(): ByteArray {
        val file = dataPath.resolve("scrobbling.key")
        if (file.exists() && file.fileSize() == KEY_BYTES.toLong()) return file.readBytes()
        val bytes = secureRandom.nextBytes(KEY_BYTES)
        file.deleteIfExists()
        if ("posix" in file.fileSystem.supportedFileAttributeViews()) {
            file.createFile(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        }
        file.writeBytes(bytes)
        return bytes
    }
}
