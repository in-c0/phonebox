package ambient

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Whole-file replace: either the old or the new bytes are visible after a crash, never a mix. */
interface SnapshotFile {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

/**
 * AES-256-GCM sealing. The cipher picks the IV (AndroidKeyStore keys refuse caller IVs), the
 * header is authenticated, so a truncated, swapped or edited file fails to open instead of
 * restoring a corrupted session.
 */
class AesGcmSealer(private val key: () -> SecretKey) {
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(MAGIC)
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "unexpected IV length ${iv.size}" }
        val body = cipher.doFinal(plain)
        return MAGIC + iv + body
    }

    fun open(sealed: ByteArray): ByteArray {
        if (sealed.size < MAGIC.size + IV_BYTES + TAG_BYTES || !sealed.copyOfRange(0, MAGIC.size).contentEquals(MAGIC))
            throw GeneralSecurityException("not an ambient session snapshot")
        val iv = sealed.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BYTES * 8, iv))
        cipher.updateAAD(MAGIC)
        return cipher.doFinal(sealed, MAGIC.size + IV_BYTES, sealed.size - MAGIC.size - IV_BYTES)
    }

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
        private val MAGIC = "PBAMB1".toByteArray(Charsets.US_ASCII)
    }
}

/** Encrypted, atomically replaced session snapshot. Any read/auth failure throws (fail closed). */
class SealedSessionStore(private val file: SnapshotFile, private val sealer: AesGcmSealer) : SessionStore {
    override fun load(): ByteArray? = file.read()?.let(sealer::open)
    override fun save(snapshot: ByteArray) = file.write(sealer.seal(snapshot))
}
