package it.x8k.brezza

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import it.x8k.brezza.core.CallChannel
import it.x8k.brezza.core.PhoneNumber
import it.x8k.brezza.core.SignalLinkBuilder

class CallConfirmationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val channel = runCatching {
            CallChannel.valueOf(intent.getStringExtra(EXTRA_CHANNEL).orEmpty())
        }.getOrNull()
        val phoneNumber = PhoneNumber.parse(intent.getStringExtra(EXTRA_NUMBER).orEmpty())
        if (channel == null || phoneNumber == null) {
            finish()
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        val title = if (channel == CallChannel.PHONE) {
            "Confermi l’apertura del dialer?"
        } else {
            "Confermi l’apertura della chat Signal?"
        }
        layout.addView(TextView(this).apply {
            text = "$title\n\n${phoneNumber.value}"
            textSize = 20f
            gravity = Gravity.CENTER
        })
        layout.addView(Button(this).apply {
            text = if (channel == CallChannel.PHONE) "Apri dialer" else "Apri Signal"
            setOnClickListener { openCallChannel(channel, phoneNumber) }
        })
        layout.addView(Button(this).apply {
            text = "Annulla"
            setOnClickListener { finish() }
        })
        setContentView(layout)
    }

    private fun openCallChannel(channel: CallChannel, phoneNumber: PhoneNumber) {
        val callIntent = if (channel == CallChannel.PHONE) {
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber.value, null))
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(SignalLinkBuilder.build(phoneNumber)))
        }
        try {
            startActivity(callIntent)
            finish()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Nessuna app disponibile per questa azione", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_NUMBER = "number"
    }
}
