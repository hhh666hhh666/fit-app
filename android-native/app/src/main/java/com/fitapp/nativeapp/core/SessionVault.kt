package com.fitapp.nativeapp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Each service origin has a separate login. Room drafts never depend on these keys. */
internal class SessionVault(context: Context, origin: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "auth-$origin"))
    private val alias = "fit-$origin"
    private val keys get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(): SecretKey = (keys.getKey(alias, null) as? SecretKey)
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()

    fun clear() = file.delete()
    fun resetKey() { clear(); keys.deleteEntry(alias) }

    fun write(data: Obj) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val payload = cipher.iv + cipher.doFinal(data.toString().toByteArray())
        val stream = file.startWrite()
        try { stream.write(payload); file.finishWrite(stream) }
        catch (ex: Exception) { file.failWrite(stream); throw ex }
    }

    fun read(): Obj? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128,bytes,0,12))
        return Obj(String(cipher.doFinal(bytes,12,bytes.size-12), Charsets.UTF_8))
    }
}
