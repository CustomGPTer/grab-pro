package uk.jj.grabpro

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import uk.jj.grabpro.secure.BioKey
import uk.jj.grabpro.secure.Crypto
import uk.jj.grabpro.secure.Guard
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.PresenceKey
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.Vault

/**
 * The app lock, built the same way as Swarm Pro's and Torus File Manager's vault:
 *  - a PIN or password that is never stored: Argon2id turns it into the key that opens the vault key,
 *  - that record sealed by the phone's security chip, so it can only be tried on this phone,
 *  - each wrong try waits longer, and everything can be erased after 10 (an option),
 *  - optional fingerprint unlock, and an optional fingerprint step before the PIN or password is even tried.
 * While Grab Pro is locked, the vault key is wiped from memory and nothing in the vault can be read.
 * Downloads carry on while locked.
 */
object AppLock {
    val locked = MutableStateFlow(false)
    /** Asks the main screen to open lock setup: 0 none, 1 turn the lock on, 2 change the PIN or password. */
    val setup = MutableStateFlow(0)
    /** Messages for the screen ("3 downloads were sealed while locked"). */
    val notes = MutableStateFlow<String?>(null)
    @Volatile private var watching = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val lockLater = Runnable { lock() }
    /** When Grab Pro was left, on the clock that keeps going while the phone sleeps. 0 = it is in front. */
    private var leftAt = 0L
    private fun lockDelay() = Prefs.LOCK_AFTER.getOrElse(Prefs.lockAfter.value) { 30 } * 1000L
    private lateinit var app: Context

    fun init(ctx: Context) {
        app = ctx.applicationContext
        Keyring.init(app)
        if (watching) return
        watching = true
        Keyring.beforeLock = { try { Pictures.wipe() } catch (_: Throwable) { } }
        Keyring.afterUnlock = {
            try { SealBox.ensure(app) } catch (_: Throwable) { }
            try {
                val n = Vault.adopt(app)
                if (n > 0) notes.value = if (n == 1) "1 download was sealed into the vault while Grab Pro was locked" else "$n downloads were sealed into the vault while Grab Pro was locked"
            } catch (_: Throwable) { }
        }
        // A lock left on with no record at all can't be opened: treat it as off.
        if (Prefs.lockOn.value && !Keyring.configured) Prefs.lockOn.value = false
        // The other way round: a PIN or password is set up but the settings no longer say so, because they couldn't be
        // read and started afresh. The lock stays on. Which of the two it was isn't known, so the box takes either.
        if (!Prefs.lockOn.value && Keyring.configured) { Prefs.lockType.value = UNKNOWN; Prefs.lockLen.value = 0; Prefs.lockOn.value = true }
        if (Prefs.lockOn.value) locked.value = true
        try {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    if (!Prefs.lockOn.value) return
                    leftAt = android.os.SystemClock.elapsedRealtime()
                    if (lockDelay() == 0L) lock() else main.postDelayed(lockLater, lockDelay())
                }
                override fun onStart(owner: LifecycleOwner) {
                    main.removeCallbacks(lockLater)
                    // A timer stands still while the phone sleeps, so the time away is checked here as well.
                    if (leftAt > 0 && android.os.SystemClock.elapsedRealtime() - leftAt >= lockDelay()) lock()
                    leftAt = 0
                }
            })
        } catch (_: Exception) { }
    }

    val on: Boolean get() = Prefs.lockOn.value

    /** Locks now and wipes the vault key from memory. */
    fun lock() { if (Prefs.lockOn.value) { Keyring.lockNow(); locked.value = true; Pictures.wipe() } }

    /** Tries a PIN or password on the lock screen. Slow on purpose (about a second): call it off the main thread. */
    fun tryPin(pin: String, layerKey: ByteArray? = null): Keyring.Result {
        val r = Keyring.unlock(pin, layerKey) { eraseAll() }
        if (r is Keyring.Result.Ok) {
            // Now it's known which it is.
            if (Prefs.lockType.value == UNKNOWN) remember(pin, password = pin.length !in 4..12 || !pin.all(Char::isDigit))
            locked.value = false
        }
        return r
    }

    /** True when the lock uses a password rather than a PIN. */
    val isPassword: Boolean get() = Prefs.lockType.value != "pin"
    /** [Prefs.lockType] when the settings were lost: the lock is on, but whether it is a PIN or a password isn't known. */
    private const val UNKNOWN = "unknown"
    /** "PIN" or "password", for messages. */
    val word: String get() = if (Prefs.lockType.value == UNKNOWN) "PIN or password" else if (isPassword) "password" else "PIN"

    private fun remember(secret: String, password: Boolean) {
        Prefs.lockType.value = if (password) "password" else "pin"
        Prefs.lockLen.value = if (password) 0 else secret.length
    }

    /** Turns the lock on with a new PIN or password. Slow (Argon2id): call off the main thread. */
    fun turnOn(secret: String, password: Boolean) {
        Keyring.create(secret); remember(secret, password)
        Prefs.lockOn.value = true
        locked.value = false
    }

    /** Turns the lock off. Refused while the vault holds files, since the vault key goes with the PIN. */
    fun turnOff(): Boolean {
        if (Vault.count(app) > 0) return false
        Keyring.destroy(); SealBox.wipe(app)
        Prefs.lockOn.value = false; Prefs.lockBio.value = false; Prefs.lockType.value = "pin"; Prefs.autoSeal.value = false
        locked.value = false
        return true
    }

    /** A new PIN or password for the same vault key (it can switch between the two). */
    fun changePin(secret: String, password: Boolean) { Keyring.changePin(secret); remember(secret, password) }

    // ---- the optional fingerprint step ----

    const val PRESENCE_LOST = "This phone's screen lock was removed or reset, so the phone deleted the key for the fingerprint step. Grab Pro's lock and vault can't be opened any more. The only way on is to erase Grab Pro's private files and start again."

    /** True when the phone asks for a fingerprint or its screen lock before the PIN or password is tried. */
    val presenceOn: Boolean get() = try { Keyring.presenceRequired } catch (_: Throwable) { false }

    private fun presenceAuthenticators(): Int =
        if (android.os.Build.VERSION.SDK_INT >= 30) BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        else BiometricManager.Authenticators.BIOMETRIC_STRONG

    /** The phone can run the fingerprint step: a screen lock on Android 11 and later, a fingerprint or face unlock on Android 10. */
    fun presenceAvailable(ctx: Context): Boolean = try {
        BiometricManager.from(ctx).canAuthenticate(presenceAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (_: Exception) { false }

    private fun promptPresence(act: FragmentActivity, title: String, sub: String, cipher: javax.crypto.Cipher, onOk: (javax.crypto.Cipher) -> Unit, onNo: (String?) -> Unit) {
        try {
            val p = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { val c = result.cryptoObject?.cipher; if (c != null) onOk(c) else onNo("The phone did not release the key") }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    val quiet = errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_CANCELED || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    onNo(if (quiet) null else errString.toString())
                }
            })
            val b = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(sub).setAllowedAuthenticators(presenceAuthenticators())
            if (android.os.Build.VERSION.SDK_INT < 30) b.setNegativeButtonText("Cancel")
            p.authenticate(b.build(), BiometricPrompt.CryptoObject(cipher))
        } catch (e: Exception) { onNo(e.message ?: "The phone could not ask") }
    }

    /** Asks the phone to release the fingerprint step's key. [onFail] gets a message (null when cancelled) and whether the key has gone for good. */
    fun askPresence(act: FragmentActivity, onKey: (ByteArray) -> Unit, onFail: (String?, Boolean) -> Unit) {
        val wrapped = try { Keyring.presenceWrapped() } catch (_: Exception) { onFail("The lock record could not be read. Try again.", false); return }
        when (val o = PresenceKey.openCipher(wrapped)) {
            is PresenceKey.Opening.Lost -> onFail(PRESENCE_LOST, true)
            is PresenceKey.Opening.Failed -> onFail(if (!presenceAvailable(act)) PRESENCE_LOST else "The fingerprint step is unavailable: ${o.message}", !presenceAvailable(act))
            is PresenceKey.Opening.Ready -> promptPresence(act, "Unlock Grab Pro", "Confirm it's you before your $word is tried", o.cipher, { c ->
                try { onKey(c.doFinal(wrapped.copyOfRange(12, wrapped.size))) } catch (_: Exception) { onFail("The phone could not release the key. Try again.", false) }
            }, { msg -> onFail(msg, false) })
        }
    }

    /**
     * Turns the fingerprint step on (Grab Pro must be unlocked). Asks twice: once to lock the new layer key with the
     * chip key, once to prove it opens again. Nothing changes unless both work. [onDone] gets null when it is on.
     */
    fun turnOnPresence(act: FragmentActivity, onDone: (String?) -> Unit) {
        if (!presenceAvailable(act)) { onDone(if (android.os.Build.VERSION.SDK_INT >= 30) "Set a screen lock (PIN, pattern or password) on this phone first. A fingerprint is optional." else "Set up a fingerprint or face unlock on this phone first."); return }
        if (!Keyring.chipBound) { onDone("The lock is not sealed by this phone's security chip, so the fingerprint step can't be used."); return }
        val layer = Crypto.random(32)
        fun fail(msg: String?) { layer.fill(0); if (!presenceOn) PresenceKey.delete(); onDone(msg ?: "The fingerprint step was not turned on") }
        val lockCipher = try { PresenceKey.enrolCipher() } catch (_: Exception) { fail("This phone could not make the key for the fingerprint step."); return }
        promptPresence(act, "Turn on the fingerprint step", "Step 1 of 2: lock the extra key", lockCipher, { c ->
            val wrapped = try { c.iv + c.doFinal(layer) } catch (_: Exception) { fail("The phone could not lock the key"); return@promptPresence }
            when (val o = PresenceKey.openCipher(wrapped)) {
                is PresenceKey.Opening.Ready -> promptPresence(act, "Turn on the fingerprint step", "Step 2 of 2: check it opens again", o.cipher, { c2 ->
                    try {
                        val back = c2.doFinal(wrapped.copyOfRange(12, wrapped.size))
                        val same = back.contentEquals(layer); back.fill(0)
                        check(same) { "The phone did not return the key" }
                        Keyring.enablePresence(wrapped, layer); layer.fill(0)
                        Prefs.lockBio.value = false
                        onDone(null)
                    } catch (e: Exception) { fail(e.message) }
                }, { msg -> fail(msg) })
                else -> fail("The phone could not reopen the key")
            }
        }, { msg -> fail(msg) })
    }

    /** Turns the fingerprint step off (Grab Pro must be unlocked). */
    fun turnOffPresence(): Boolean = try { Keyring.disablePresence(); true } catch (_: Exception) { false }

    /** The phone has a fingerprint or face unlock strong enough to release the vault key. */
    fun strongBiometric(ctx: Context): Boolean = try {
        BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (_: Exception) { false }

    private fun prompt(act: FragmentActivity, title: String, sub: String?, negative: String, crypto: BiometricPrompt.CryptoObject?, onOk: (BiometricPrompt.AuthenticationResult) -> Unit, onNo: () -> Unit = {}) {
        try {
            val p = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onOk(result) }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onNo() }
            })
            val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).apply { if (sub != null) setSubtitle(sub) }.setNegativeButtonText(negative)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build()
            if (crypto != null) p.authenticate(info, crypto) else p.authenticate(info)
        } catch (_: Exception) { onNo() }
    }

    /** Unlocks with a fingerprint: the match releases the vault key. */
    fun askBiometric(act: FragmentActivity, onFail: (String) -> Unit = {}, onOk: () -> Unit) {
        val c = BioKey.unlockCipher(act) ?: run {
            if (Prefs.lockBio.value) { Prefs.lockBio.value = false; onFail("Fingerprint unlock was turned off because the phone's fingerprints changed. Use your $word, then turn it on again in Settings.") }
            return
        }
        prompt(act, "Unlock Grab Pro", null, "Use $word", BiometricPrompt.CryptoObject(c), { r ->
            val ok = r.cryptoObject?.cipher?.let { BioKey.finishUnlock(act, it) } ?: false
            if (ok) { locked.value = false; onOk() } else onFail("Fingerprint didn't unlock it. Use your $word.")
        })
    }

    /** Sets up fingerprint unlock (Grab Pro must be unlocked). */
    fun enrolBiometric(act: FragmentActivity, onDone: (Boolean) -> Unit) {
        val c = try { BioKey.enrolCipher() } catch (_: Exception) { onDone(false); return }
        prompt(act, "Use your fingerprint for Grab Pro", "Touch the sensor to turn it on", "Not now", BiometricPrompt.CryptoObject(c), { r ->
            val ok = try { r.cryptoObject?.cipher?.let { BioKey.finishEnrol(act, it); true } ?: false } catch (_: Exception) { false }
            Prefs.lockBio.value = ok; onDone(ok)
        }, { onDone(false) })
    }

    /** "Confirm it's you" with a fingerprint (no key released), for taking files out of the vault. */
    fun confirmBiometric(act: FragmentActivity, onOk: () -> Unit, onPin: () -> Unit) =
        prompt(act, "Confirm it's you", "To take this file out of the vault", "Use $word", null, { onOk() }, onPin)

    /**
     * After too many wrong tries, with Erase turned on: the vault, every private download and the browsing
     * history go, and the app lock is turned off. Files already saved to the phone's folders are not touched.
     */
    fun eraseAll() {
        val c = app
        try { Vault.wipe(c) } catch (_: Exception) { }
        try { SealBox.wipe(c) } catch (_: Exception) { }
        try { Library.privateDir(c).listFiles()?.forEach { it.delete() } } catch (_: Exception) { }
        try { Places.clearHistory() } catch (_: Exception) { }
        try { DownloadStore.tasks.value.filter { it.privateFile || it.outputUri?.startsWith("vault:") == true }.forEach { DownloadStore.remove(it.id) } } catch (_: Exception) { }
        Keyring.destroy()
        val w = word
        Prefs.lockOn.value = false; Prefs.lockBio.value = false; Prefs.lockType.value = "pin"; Prefs.autoSeal.value = false
        locked.value = false
        notes.value = "Too many wrong ${w}s: Grab Pro erased its private files and turned the app lock off"
    }

    fun describe(r: Keyring.Result): String { val w = word; return when (r) {
        is Keyring.Result.Ok -> ""
        is Keyring.Result.Wrong -> if (r.waitMs > 0) "That $w isn't right. Wait ${Guard.describe(r.waitMs)} before trying again." else "That $w isn't right. Try again."
        is Keyring.Result.Wait -> "Too many wrong ${w}s. Try again in ${Guard.describe(r.waitMs)}."
        is Keyring.Result.Erased -> "Too many wrong ${w}s. Grab Pro has erased its private files."
        is Keyring.Result.NoMemory -> "Not enough free memory to check the $w. Close other apps and try again."
        is Keyring.Result.Unreadable -> "Your phone couldn't read the lock's record just now, so your $w wasn't tried and nothing was counted. Restart the phone, then try again."
        is Keyring.Result.NeedPresence -> "Confirm with your fingerprint or screen lock first, then your $w is tried."
    } }
}
