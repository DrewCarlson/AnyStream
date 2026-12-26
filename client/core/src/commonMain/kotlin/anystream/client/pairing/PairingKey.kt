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
package anystream.client.pairing

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.ktor.util.sha256
import kotlin.io.encoding.Base64

private val BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
private const val KEY_BYTES = 16
private val ecdsa get() = CryptographyProvider.Default.get(ECDSA)

internal fun createSecret(): String = BASE64.encode(CryptographyRandom.nextBytes(KEY_BYTES))

/** Signs the answers of a device. It only exists as long as the code with its [id] is shown. */
internal class PairingKey private constructor(
    private val keys: ECDSA.KeyPair,
    private val publicKey: ByteArray,
) {
    val id: String = idOf(publicKey)

    /** @param request the line that is answered, so that the answer is worth nothing for another one. */
    suspend fun sign(
        request: String,
        answer: String,
    ): String {
        val signature = keys.privateKey
            .signatureGenerator(SHA256, ECDSA.SignatureFormat.DER)
            .generateSignature("$request\n$answer".encodeToByteArray())
        return "${BASE64.encode(publicKey)} ${BASE64.encode(signature)} $answer"
    }

    companion object {
        suspend fun create(): PairingKey {
            val keys = ecdsa.keyPairGenerator(EC.Curve.P256).generateKey()
            return PairingKey(keys, keys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW))
        }

        /** The answer in [line], or null when it isn't one to [request] from the device with the key [keyId]. */
        suspend fun verify(
            keyId: String,
            request: String,
            line: String,
        ): String? {
            val parts = line.split(' ', limit = 3)
            if (parts.size != 3) return null
            val publicKey = BASE64.decode(parts[0])
            if (idOf(publicKey) != keyId) return null
            val isValid = ecdsa
                .publicKeyDecoder(EC.Curve.P256)
                .decodeFromByteArray(EC.PublicKey.Format.RAW, publicKey)
                .signatureVerifier(SHA256, ECDSA.SignatureFormat.DER)
                .tryVerifySignature("$request\n${parts[2]}".encodeToByteArray(), BASE64.decode(parts[1]))
            return parts[2].takeIf { isValid }
        }

        private fun idOf(publicKey: ByteArray): String = BASE64.encode(sha256(publicKey), endIndex = KEY_BYTES)
    }
}
