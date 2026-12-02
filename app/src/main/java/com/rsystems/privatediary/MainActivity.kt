package com.rsystems.privatediary

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import java.io.File
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One screen: unlock, write, lock. Everything is encrypted with a key derived
 * from the passphrase with Argon2id; the only file is filesDir/diary.enc.
 */
class MainActivity : Activity() {

    private val rand = SecureRandom()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var passphrase: EditText
    private lateinit var passphrase2: EditText
    private lateinit var diary: EditText
    private lateinit var unlockButton: Button
    private lateinit var lockButton: Button

    private var key: ByteArray? = null
    private var salt: ByteArray? = null
    private var unlocked = false
    private var saveRunnable: Runnable? = null

    private val file: File by lazy { File(filesDir, "diary.enc") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        try {
            buildUi()
            refreshLockState()
        } catch (t: Throwable) {
            showFullScreenError("STARTUP FAILED: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(root) }

        val title = TextView(this).apply {
            text = "Private Diary"
            textSize = 22f
            gravity = Gravity.START
        }
        root.addView(title)

        status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(6), 0, dp(10))
        }
        root.addView(status)

        passphrase = EditText(this).apply {
            hint = "Passphrase"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        root.addView(passphrase)

        passphrase2 = EditText(this).apply {
            hint = "Repeat passphrase"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            visibility = View.GONE
        }
        root.addView(passphrase2)

        unlockButton = Button(this).apply {
            text = "Unlock"
            setOnClickListener { onUnlockClicked() }
        }
        root.addView(unlockButton)

        diary = EditText(this).apply {
            hint = "Write here"
            gravity = Gravity.TOP or Gravity.START
            minLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            visibility = View.GONE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = scheduleSave()
            })
        }
        root.addView(diary)

        lockButton = Button(this).apply {
            text = "Lock"
            visibility = View.GONE
            setOnClickListener { lock() }
        }
        root.addView(lockButton)

        setContentView(scroll)
    }

    private fun refreshLockState() {
        if (file.exists()) {
            status.text = "Locked. ${file.length()} bytes on disk."
            unlockButton.text = "Unlock"
            passphrase2.visibility = View.GONE
        } else {
            status.text = "No diary yet. Choose a passphrase (type it twice)."
            unlockButton.text = "Create diary"
            passphrase2.visibility = View.VISIBLE
        }
        diary.visibility = View.GONE
        lockButton.visibility = View.GONE
        unlocked = false
        key = null
    }

    private fun showFullScreenError(message: String) {
        val tv = TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(Color.RED)
            setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        setContentView(tv)
    }

    // ---------- unlock / create ----------

    private fun onUnlockClicked() {
        val pass = passphrase.text.toString()
        if (pass.isEmpty()) {
            toast("passphrase required")
            return
        }
        try {
            if (file.exists()) {
                unlockExisting(pass)
            } else {
                if (pass != passphrase2.text.toString()) {
                    toast("passphrases do not match")
                    return
                }
                createNew(pass)
            }
        } catch (t: Throwable) {
            failClosed("unlock failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun createNew(pass: String) {
        val newSalt = ByteArray(SALT_LEN).also { rand.nextBytes(it) }
        val derived = deriveKey(pass, newSalt)
        writeCiphertext(derived, newSalt, "")
        key = derived
        salt = newSalt
        enterUnlocked()
    }

    private fun unlockExisting(pass: String) {
        val bytes = file.readBytes()
        if (bytes.size < MAGIC.size + SALT_LEN + IV_LEN + 16) {
            throw IllegalStateException("file too short (${bytes.size} bytes)")
        }
        if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw IllegalStateException("not a diary file (bad magic)")
        }
        val fileSalt = bytes.copyOfRange(MAGIC.size, MAGIC.size + SALT_LEN)
        val derived = deriveKey(pass, fileSalt)
        val plain = try {
            decrypt(derived, bytes)
        } catch (t: Throwable) {
            Arrays.fill(derived, 0)
            showCouldNotOpen(t)
            return
        }
        key = derived
        salt = fileSalt
        diary.setText(plain)
        enterUnlocked()
    }

    private fun enterUnlocked() {
        unlocked = true
        passphrase.setText("")
        passphrase2.setText("")
        passphrase.visibility = View.GONE
        passphrase2.visibility = View.GONE
        unlockButton.visibility = View.GONE
        diary.visibility = View.VISIBLE
        lockButton.visibility = View.VISIBLE
        status.text = "Unlocked. ${file.length()} bytes on disk. Autosave is on."
    }

    private fun showCouldNotOpen(t: Throwable) {
        status.setTextColor(Color.RED)
        status.text = "could not open diary — ${file.length()} bytes — " +
            "${t.javaClass.simpleName}: ${t.message}"
        val copy = Button(this).apply {
            text = "copy encrypted file"
            setOnClickListener { copyCiphertext() }
        }
        root.addView(copy)
    }

    private fun copyCiphertext() {
        try {
            val dest = File(cacheDir, "diary.enc")
            file.copyTo(dest, overwrite = true)
            status.setTextColor(Color.DKGRAY)
            status.text = "copied ${dest.length()} bytes to ${dest.absolutePath}"
        } catch (t: Throwable) {
            status.setTextColor(Color.RED)
            status.text = "copy failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    // ---------- save / lock ----------

    private fun scheduleSave() {
        if (!unlocked) return
        saveRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable { persist(quiet = true) }
        saveRunnable = r
        main.postDelayed(r, AUTOSAVE_MS)
    }

    /** Returns true when the ciphertext on disk matches the buffer. */
    private fun persist(quiet: Boolean): Boolean {
        val k = key ?: return false
        val s = salt ?: return false
        val text = diary.text.toString()
        return try {
            writeCiphertext(k, s, text)
            if (!quiet) toast("saved")
            status.setTextColor(Color.DKGRAY)
            status.text = "saved ${text.length} chars, ${file.length()} bytes on disk"
            true
        } catch (first: Throwable) {
            try {
                writeCiphertext(k, s, text)   // one retry, buffer untouched
                status.text = "saved after retry"
                true
            } catch (second: Throwable) {
                status.setTextColor(Color.RED)
                status.text = "SAVE FAILED - do not close — " +
                    "${second.javaClass.simpleName}: ${second.message}"
                lockButton.text = "Retry save"
                lockButton.setOnClickListener { persist(quiet = false) }
                false
            }
        }
    }

    private fun lock() {
        if (unlocked && !persist(quiet = false)) {
            toast("not locking: save failed")
            return
        }
        saveRunnable?.let { main.removeCallbacks(it) }
        key?.let { Arrays.fill(it, 0) }
        key = null
        diary.setText("")
        passphrase.visibility = View.VISIBLE
        lockButton.text = "Lock"
        lockButton.setOnClickListener { lock() }
        refreshLockState()
        status.setTextColor(Color.DKGRAY)
    }

    override fun onPause() {
        super.onPause()
        if (unlocked) persist(quiet = true)
    }

    override fun onStop() {
        super.onStop()
        if (unlocked) persist(quiet = true)
    }

    // ---------- crypto ----------

    private fun deriveKey(pass: String, salt: ByteArray): ByteArray {
        val res = argon.hash(
            Argon2Mode.ARGON2_ID,
            pass.toByteArray(Charsets.UTF_8),
            salt,
            ARGON_T_COST,
            ARGON_M_COST,
            ARGON_PARALLELISM,
            KEY_LEN
        )
        return res.rawHashAsByteArray()
    }

    private fun writeCiphertext(k: ByteArray, s: ByteArray, plaintext: String) {
        val iv = ByteArray(IV_LEN).also { rand.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = java.io.ByteArrayOutputStream()
        out.write(MAGIC)
        out.write(s)
        out.write(iv)
        out.write(ct)
        val bytes = out.toByteArray()
        val tmp = File(filesDir, "diary.enc.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun decrypt(k: ByteArray, bytes: ByteArray): String {
        val ivOff = MAGIC.size + SALT_LEN
        val iv = bytes.copyOfRange(ivOff, ivOff + IV_LEN)
        val ct = bytes.copyOfRange(ivOff + IV_LEN, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun failClosed(message: String) {
        status.setTextColor(Color.RED)
        status.text = message
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private val MAGIC = "PDIARY1".toByteArray(Charsets.US_ASCII)
        private const val SALT_LEN = 16
        private const val IV_LEN = 12
        private const val KEY_LEN = 32
        private const val ARGON_T_COST = 3
        private const val ARGON_M_COST = 65536   // 64 MiB
        private const val ARGON_PARALLELISM = 2
        private const val AUTOSAVE_MS = 700L
        private val argon = Argon2Kt()
    }
}
