package cc.catsuki.nekoplay

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

internal class AndroidSourceSessionVault(context: Context) : SourceSessionVault {
    private val dir = File(context.noBackupFilesDir, "source-sessions")
    private val alias = "nekoplay.source-sessions"
    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun key(): SecretKey = keyStore.getKey(alias, null) as? SecretKey
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            init(spec)
            generateKey()
        }

    private fun file(key: String) = File(dir, Hash.md5(key.encodeToByteArray()))

    override fun read(key: String): String? {
        val file = file(key)
        if (!file.exists()) return null
        val data = Base64.decode(file.readText())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        cipher.updateAAD(key.encodeToByteArray())
        return cipher.doFinal(data.copyOfRange(12, data.size)).decodeToString()
    }

    override fun write(key: String, value: String?) {
        val file = file(key)
        if (value == null) {
            check(!file.exists() || file.delete())
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(key.encodeToByteArray())
        dir.mkdirs()
        file.writeTextAtomic(Base64.encode(cipher.iv + cipher.doFinal(value.encodeToByteArray())))
    }
}
