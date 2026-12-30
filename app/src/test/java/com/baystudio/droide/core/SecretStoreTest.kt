package com.baystudio.droide.core

import android.app.Application
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Runs the real store against an in-memory stand-in for Android's key storage that can be made to fail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SecretStoreTest {
    private val store by lazy { SecretStore(RuntimeEnvironment.getApplication()) }

    @Before fun install() { failing = false; key = null; Security.addProvider(FakeKeyStorage()) }
    @After fun remove() { Security.removeProvider("AndroidKeyStore") }

    @Test fun aMomentaryKeyStorageFailureDoesNotEraseTheSavedKey() {
        store.put("openai", "unit-test-secret")
        assertEquals("unit-test-secret", store.get("openai"))
        failing = true
        repeat(3) { assertEquals("", store.get("openai")) }
        failing = false
        assertEquals("unit-test-secret", store.get("openai"))
    }

    @Test fun aKeyThatCanNoLongerBeReadIsReplacedByANewOne() {
        store.put("openai", "old-secret")
        key = null // The phone lost its key, so the old value can never be read again.
        assertEquals("", store.get("openai"))
        store.put("openai", "new-secret")
        assertEquals("new-secret", store.get("openai"))
        store.remove("openai")
        assertEquals("", store.get("openai"))
    }

    private class FakeKeyStorage : Provider("AndroidKeyStore", 1.0, "Test key storage") {
        init {
            putService(object : Service(this, "KeyStore", "AndroidKeyStore", "fake", null, null) {
                override fun newInstance(parameter: Any?): Any = Keys()
            })
            putService(object : Service(this, "KeyGenerator", "AES", "fake", null, null) {
                override fun newInstance(parameter: Any?): Any = Generator()
            })
        }
    }

    private class Generator : KeyGeneratorSpi() {
        override fun engineInit(random: SecureRandom?) = Unit
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
    }

    private class Keys : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key? {
            if (failing) throw ProviderException("Key storage is busy")
            return key
        }
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date? = null
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineContainsAlias(alias: String?): Boolean = key != null
        override fun engineSize(): Int = 0
        override fun engineIsKeyEntry(alias: String?): Boolean = true
        override fun engineIsCertificateEntry(alias: String?): Boolean = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
    }

    private companion object {
        var failing = false
        var key: SecretKey? = null
    }
}
