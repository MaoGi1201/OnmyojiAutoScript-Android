// SPDX-License-Identifier: AGPL-3.0-only
// Receives the RemoteInput result and hands the code to PairingService.
//
// Why a broadcast hop instead of pointing the RemoteInput action at the service directly:
// on ColorOS the result bundle never reaches a foreground-service target, so the service
// stays stuck on "service found". A broadcast carries the bundle reliably; the receiver then
// starts the service with the code as a plain extra.
package com.oas.android.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

class PairingCodeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(PairingService.KEY_CODE)?.toString()?.trim().orEmpty()
        if (code.length != 6) return
        PairingService.submit(context, code)
    }
}
