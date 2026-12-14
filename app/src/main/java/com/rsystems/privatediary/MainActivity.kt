package com.rsystems.privatediary

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Multi-entry encrypted diary. Three screens, all platform views:
 * gate -> entry list -> editor. Everything lives in filesDir/diary.enc,
 * AES-256-GCM under an Argon2id passphrase key; the plaintext is a JSON
 * document (v2) holding every entry with its title and timestamps. A file
 * written by the first version (a single plaintext blob) is migrated on
 * first unlock into one titled entry.
 */
class MainActivity : Activity() {

    private val rand = SecureRandom()
    private val main = Handler(Looper.getMainLooper())
    private val argon = Argon2Kt()
    private val entries = ArrayList<Entry>()

    private var key: ByteArray? = null
    private var salt: ByteArray? = null
    private var unlocked = false
    private var saveRunnable: Runnable? = null
    private var current: Entry? = null

    private var status: TextView? = null
    private var headerMeta: TextView? = null
    private var titleField: EditText? = null
    private var bodyField: EditText? = null
    private lateinit var passphrase: EditText
    private lateinit var passphrase2: EditText
    private lateinit var gateButton: Button

    private val file: File by lazy { File(filesDir, "diary.enc") }

    private class Entry(
        var title: String,
        var body: String,
        var created: Long,
        var updated: Long,
        var id: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(BG))
        try {
            showGate()
        } catch (t: Throwable) {
            showFullScreenError("STARTUP FAILED: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ---------- view helpers ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun newScreen(): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(col)
        }
        setContentView(scroll)
        return col
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = t
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun passwordField(hintText: String): EditText =
        EditText(this).apply {
            hint = hintText
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }

    private fun multilineField(hintText: String, lines: Int): EditText =
        EditText(this).apply {
            hint = hintText
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 16f
            gravity = Gravity.TOP or Gravity.START
            minLines = lines
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

    private fun action(text: String, accent: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (accent) BG else TEXT)
            if (accent) setBackgroundColor(ACCENT)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

    private fun smallButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(TEXT)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { onClick() }
        }

    private fun divider() {
        // spacer used between cards is handled by layout margins
    }

    private fun stamp(e: Entry): String {
        val created = fmt(e.created)
        return if (e.updated > e.created + 1000) "Created $created · edited ${fmt(e.updated)}" else created
    }

    private fun fmt(ms: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(ms))

    private fun showFullScreenError(message: String) {
        val tv = TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(DANGER)
            setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        setContentView(tv)
    }

    // ---------- gate ----------

    private fun showGate() {
        current = null
        val col = newScreen()
        col.addView(label(APP_NAME, 26f, TEXT, bold = true))
        col.addView(label("Encrypted on this device only. Nothing leaves the phone.", 12f, DIM))

        status = label(
            if (file.exists()) "Locked. ${entries.size} entries in ${file.length()} bytes."
            else "No diary yet. Choose a passphrase and type it twice.",
            13f, DIM
        ).apply { setPadding(0, dp(10), 0, dp(6)) }
        col.addView(status!!)

        passphrase = passwordField("Passphrase")
        col.addView(passphrase)
        passphrase2 = passwordField("Repeat passphrase").apply {
            visibility = if (file.exists()) View.GONE else View.VISIBLE
        }
        col.addView(passphrase2)

        gateButton = action(if (file.exists()) "Unlock" else "Create diary", accent = true) { onGateClicked() }
        col.addView(gateButton)
    }

    private fun onGateClicked() {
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
            status?.setTextColor(DANGER)
            status?.text = "unlock failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun createNew(pass: String) {
        val newSalt = ByteArray(SALT_LEN).also { rand.nextBytes(it) }
        val derived = deriveKey(pass, newSalt)
        key = derived
        salt = newSalt
        entries.clear()
        persist(quiet = true)
        scheduleSave()
        unlocked = true
        passphrase.setText("")
        passphrase2.setText("")
        showList()
    }

    private fun unlockExisting(pass: String) {
        val bytes = file.readBytes()
        if (bytes.size < MAGIC.size + SALT_LEN + IV_LEN) throw IllegalStateException("file too short")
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
        parse(plain)
        unlocked = true
        passphrase.setText("")
        passphrase2.setText("")
        showList()
    }

    private fun showCouldNotOpen(t: Throwable) {
        status?.setTextColor(DANGER)
        status?.text = "could not open diary - ${file.length()} bytes - " +
            "${t.javaClass.simpleName}: ${t.message}"
        val copy = action("copy encrypted file") { copyCiphertext() }
        (status?.parent as? LinearLayout)?.addView(copy)
    }

    private fun copyCiphertext() {
        try {
            val dest = File(cacheDir, "diary.enc")
            file.copyTo(dest, overwrite = true)
            status?.setTextColor(DIM)
            status?.text = "copied ${dest.length()} bytes to ${dest.absolutePath}"
        } catch (t: Throwable) {
            status?.setTextColor(DANGER)
            status?.text = "copy failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    // ---------- entry list ----------

    private fun showList() {
        current = null
        val col = newScreen()

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(APP_NAME, 24f, TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(smallButton("Lock") { lock() })
        col.addView(head)

        status = label(listStatus(), 12f, DIM).apply { setPadding(0, dp(4), 0, dp(2)) }
        col.addView(status!!)

        col.addView(action("+  New entry", accent = true) { newEntry() })

        if (entries.isEmpty()) {
            col.addView(label("No entries yet. Tap new entry to write the first one.", 14f, DIM).apply {
                setPadding(0, dp(18), 0, 0)
            })
            return
        }

        for (e in sorted()) {
            col.addView(entryCard(e))
        }
        divider()
    }

    private fun listStatus(): String =
        if (entries.isEmpty()) "0 entries · ${file.length()} bytes on disk"
        else "${entries.size} ${if (entries.size == 1) "entry" else "entries"} · ${file.length()} bytes on disk"

    private fun sorted(): List<Entry> = entries.sortedByDescending { it.updated }

    private fun entryCard(e: Entry): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(14), dp(12), dp(14), dp(10))
            isClickable = true
            setOnClickListener { edit(e) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        box.addView(label(titleOf(e), 17f, TEXT, bold = true))
        box.addView(label(stamp(e), 11f, DIM))
        val preview = e.body.replace("\n", " ").trim()
        if (preview.isNotEmpty()) {
            box.addView(label(
                if (preview.length > 120) preview.take(120) + "..." else preview,
                13f, DIM
            ).apply { setPadding(0, dp(6), 0, 0) })
        }
        val open = Button(this).apply {
            text = "Open"
            isAllCaps = false
            textSize = 13f
            setTextColor(ACCENT)
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { edit(e) }
        }
        box.addView(open)
        return box
    }

    private fun titleOf(e: Entry): String =
        if (e.title.isNotBlank()) e.title.trim()
        else {
            val first = e.body.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (first.isEmpty()) "Untitled" else if (first.length > 48) first.take(48) + "..." else first
        }

    private fun newEntry() {
        val now = System.currentTimeMillis()
        val e = Entry("", "", now, now, UUID.randomUUID().toString())
        entries.add(e)
        edit(e)
    }

    // ---------- editor ----------

    private fun edit(e: Entry) {
        current = e
        val col = newScreen()

        col.addView(smallButton("< All entries") { showList() })

        titleField = EditText(this).apply {
            hint = "Title"
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 20f
            setSingleLine(true)
            setText(e.title)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    e.title = s?.toString().orEmpty()
                    touch(e)
                }
            })
        }
        col.addView(titleField)

        headerMeta = label(stamp(e), 11f, DIM).apply { setPadding(0, 0, 0, dp(8)) }
        col.addView(headerMeta)

        bodyField = multilineField("Write here", 14).apply {
            setText(e.body)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    e.body = s?.toString().orEmpty()
                    touch(e)
                }
            })
        }
        col.addView(bodyField)

        col.addView(action("Save now", accent = true) { persist(quiet = false) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        row.addView(smallButton("Delete") { confirmDelete(e) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(smallButton("All entries") { showList() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(smallButton("Lock") { lock() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        col.addView(row)
    }

    private fun touch(e: Entry) {
        e.updated = System.currentTimeMillis()
        headerMeta?.text = stamp(e)
        scheduleSave()
    }

    private fun confirmDelete(e: Entry) {
        AlertDialog.Builder(this)
            .setTitle("Delete entry?")
            .setMessage("\"${titleOf(e)}\" will be removed. This cannot be undone.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                entries.remove(e)
                persist(quiet = true)
                showList()
                toast("entry deleted")
            }
            .show()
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
        return try {
            writeCiphertext(k, s, serialize())
            if (!quiet) toast("saved")
            status?.setTextColor(DIM)
            status?.text = listStatus()
            true
        } catch (first: Throwable) {
            try {
                writeCiphertext(k, s, serialize())   // one retry, buffer untouched
                status?.text = "saved after retry"
                true
            } catch (second: Throwable) {
                status?.setTextColor(DANGER)
                status?.text = "SAVE FAILED - do not close - " +
                    "${second.javaClass.simpleName}: ${second.message}"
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
        unlocked = false
        current = null
        entries.clear()
        showGate()
    }

    override fun onBackPressed() {
        if (unlocked && current != null) {
            showList()
        } else if (unlocked) {
            lock()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        if (unlocked) persist(quiet = true)
    }

    override fun onStop() {
        super.onStop()
        if (unlocked) persist(quiet = true)
    }

    // ---------- storage format ----------

    private fun serialize(): String {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("body", e.body)
                put("created", e.created)
                put("updated", e.updated)
            })
        }
        return JSONObject().apply {
            put("v", 2)
            put("entries", arr)
        }.toString()
    }

    private fun parse(plain: String) {
        entries.clear()
        try {
            val o = JSONObject(plain)
            if (o.optInt("v", 0) >= 2) {
                val arr = o.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val jo = arr.getJSONObject(i)
                    val created = jo.optLong("created", file.lastModified())
                    entries.add(
                        Entry(
                            jo.optString("title", ""),
                            jo.optString("body", ""),
                            created,
                            jo.optLong("updated", created),
                            jo.optString("id", UUID.randomUUID().toString())
                        )
                    )
                }
                return
            }
        } catch (ignored: Throwable) {
            // not JSON: a file from the single-blob version
        }
        if (plain.isNotBlank()) {
            val legacy = file.lastModified()
            entries.add(Entry("Diary", plain, legacy, legacy, UUID.randomUUID().toString()))
        }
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

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val APP_NAME = "Systems"
        private val BG = 0xFF101014.toInt()
        private val CARD = 0xFF1C1C22.toInt()
        private val TEXT = 0xFFEDEDF2.toInt()
        private val DIM = 0xFF9A9AA6.toInt()
        private val ACCENT = 0xFF7EB0FF.toInt()
        private val DANGER = 0xFFFF7A7A.toInt()

        private val MAGIC = "PDIARY1".toByteArray(Charsets.US_ASCII)
        private const val SALT_LEN = 16
        private const val IV_LEN = 12
        private const val KEY_LEN = 32
        private const val ARGON_T_COST = 3
        private const val ARGON_M_COST = 65536   // 64 MiB
        private const val ARGON_PARALLELISM = 2
        private const val AUTOSAVE_MS = 700L
    }
}