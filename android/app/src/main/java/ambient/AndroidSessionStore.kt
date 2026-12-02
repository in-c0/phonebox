package ambient

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Production store for Ambient AI sessions.
 *
 * Supported devices: Android 6.0 (API 23)+. AndroidKeyStore AES keys do not exist on API 21–22,
 * and keeping voice drafts in plaintext there is not acceptable, so Ambient AI is unavailable on
 * those devices (the rest of PhoneBox keeps minSdk 21). [create] throws instead of degrading.
 *
 * The file lives in noBackupFilesDir: the hardware-bound key is never backed up, so a restored
 * ciphertext could not be opened anyway.
 */
object AndroidSessionStore {
    const val MIN_SDK = Build.VERSION_CODES.M
    private const val ALIAS = "phonebox.ambient.sessions.v1"
    private const val FILE = "ambient-sessions.bin"

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK

    fun create(context: Context): SessionStore {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw UnsupportedOperationException("Ambient AI needs Android 6.0 or later")
        val file = AtomicSnapshotFile(File(context.noBackupFilesDir, FILE))
        return SealedSessionStore(file, AesGcmSealer(::key))
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    @Synchronized private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return newKey()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun newKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}

/** android.util.AtomicFile: write to a temp file, fsync, rename; a torn write keeps the old copy. */
class AtomicSnapshotFile(file: File) : SnapshotFile {
    private val atomic = AtomicFile(file)
    override fun read(): ByteArray? = try { atomic.readFully() } catch (_: FileNotFoundException) { null }
    override fun write(bytes: ByteArray) {
        val out = atomic.startWrite()
        try { out.write(bytes); atomic.finishWrite(out) } catch (e: Exception) { atomic.failWrite(out); throw e }
    }
}
