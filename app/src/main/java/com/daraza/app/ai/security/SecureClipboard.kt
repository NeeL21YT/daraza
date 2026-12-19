package com.daraza.app.ai.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/** Copies a secret flagged as sensitive (so the system hides it in clipboard previews) and clears it again after a minute. */
object SecureClipboard {
    const val CLEAR_AFTER_MILLIS = 60_000L

    fun copy(context: Context, label: String, secret: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, secret)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                // Only clear it if it still holds OUR secret: never wipe something the user copied since.
                val current = cm.primaryClip?.getItemAt(0)?.text?.toString()
                if (current == secret) {
                    if (android.os.Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            } catch (_: Exception) {}
        }, CLEAR_AFTER_MILLIS)
    }
}
