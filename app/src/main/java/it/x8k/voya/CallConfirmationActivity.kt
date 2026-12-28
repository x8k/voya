package it.x8k.voya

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
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.PhoneNumber
import it.x8k.voya.core.SignalLinkBuilder

class CallConfirmationActivity : Activity() {
    private val registry by lazy {
        (application as VoyaApplication).container.callConfirmationRegistry
    }
    private var confirmationToken: CallConfirmationRegistry.Token? = null
    private var confirmationRequest: CallRequest? = null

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
        val request = CallRequest(channel, phoneNumber.value)
        val token = readToken(intent)
        if (token == null || !registry.isCurrent(token, request)) {
            rejectConfirmation()
            return
        }
        confirmationToken = token
        confirmationRequest = request
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        val title = getString(
            if (channel == CallChannel.PHONE) {
                R.string.confirm_phone_title
            } else {
                R.string.confirm_signal_title
            },
        )
        layout.addView(TextView(this).apply {
            text = getString(R.string.confirmation_number_format, title, phoneNumber.value)
            textSize = 20f
            gravity = Gravity.CENTER
        })
        layout.addView(Button(this).apply {
            id = R.id.call_confirm_button
            text = getString(
                if (channel == CallChannel.PHONE) R.string.open_dialer else R.string.open_signal,
            )
            setOnClickListener { openCallChannel() }
        })
        layout.addView(Button(this).apply {
            id = R.id.call_cancel_button
            text = getString(R.string.cancel)
            setOnClickListener {
                confirmationToken?.let(registry::invalidate)
                clearConfirmation()
                finish()
            }
        })
        setContentView(layout)
    }

    private fun openCallChannel() {
        val token = confirmationToken
        val request = confirmationRequest
        if (token == null || request == null || !registry.consume(token, request)) {
            rejectConfirmation()
            return
        }
        clearConfirmation()
        val callIntent = if (request.channel == CallChannel.PHONE) {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${request.number}"))
        } else {
            val link = SignalLinkBuilder.build(requireNotNull(PhoneNumber.parse(request.number)))
            if (link == null) {
                Toast.makeText(this, SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            Intent(Intent.ACTION_VIEW, Uri.parse(link))
        }
        try {
            startActivity(callIntent)
            finish()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.no_app_available), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun readToken(intent: Intent): CallConfirmationRegistry.Token? {
        val id = intent.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() }
            ?: return null
        val requestedAt = intent.getLongExtra(EXTRA_REQUESTED_AT, Long.MIN_VALUE)
        if (requestedAt == Long.MIN_VALUE) {
            return null
        }
        return CallConfirmationRegistry.Token(id, requestedAt)
    }

    private fun clearConfirmation() {
        confirmationToken = null
        confirmationRequest = null
    }

    private fun rejectConfirmation() {
        Toast.makeText(this, getString(R.string.confirmation_expired), Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_REQUESTED_AT = "requested_at"
    }
}
