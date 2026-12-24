package com.algospider.airbridge.continuity

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

object CallBridge {

    private var telephonyCallback: Any? = null

    fun hasPhoneState(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    fun hasCallLog(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    fun hasAnswerPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun registerCallListener(context: Context) {
        if (!hasPhoneState(context)) return
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallback == null) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    val stateStr = when (state) {
                        TelephonyManager.CALL_STATE_RINGING -> "ringing"
                        TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"
                        else -> "idle"
                    }
                    if (stateStr == "idle") {
                        ContinuityHub.sendEventToMac(
                            context,
                            "call_state",
                            JSONObject().put("state", "idle").put("number", "").put("displayName", "")
                        )
                    }
                }
            }
            try {
                tm.registerTelephonyCallback(context.mainExecutor, cb)
                telephonyCallback = cb
            } catch (_: Throwable) {
            }
        }
    }

    fun unregisterCallListener(context: Context) {
        val cb = telephonyCallback ?: return
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cb is TelephonyCallback) {
            try {
                tm.unregisterTelephonyCallback(cb)
            } catch (_: Throwable) {
            }
        }
        telephonyCallback = null
    }

    fun getCallLog(context: Context, limit: Int = 40): JSONObject {
        if (!hasCallLog(context)) {
            return JSONObject()
                .put("ok", false)
                .put("permissionRequired", "READ_CALL_LOG")
                .put("error", "Grant Call Log permission on Galaxy S25")
                .put("calls", JSONArray())
        }
        val arr = JSONArray()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(CallLog.Calls._ID)
                val numIdx = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val nameIdx = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val typeIdx = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val dateIdx = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val durIdx = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
                while (c.moveToNext() && arr.length() < limit) {
                    val number = c.getString(numIdx).orEmpty()
                    val cachedName = c.getString(nameIdx).orEmpty()
                    val name = cachedName.ifBlank { SmsBridge.lookupContactName(context, number) }
                    val typeLabel = when (c.getInt(typeIdx)) {
                        CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                        CallLog.Calls.MISSED_TYPE -> "MISSED"
                        CallLog.Calls.REJECTED_TYPE -> "REJECTED"
                        else -> "OTHER"
                    }
                    arr.put(
                        JSONObject()
                            .put("id", c.getLong(idIdx))
                            .put("number", number)
                            .put("name", name)
                            .put("type", typeLabel)
                            .put("dateMs", c.getLong(dateIdx))
                            .put("durationSec", c.getLong(durIdx))
                    )
                }
            }
        } catch (t: Throwable) {
            return JSONObject().put("ok", false).put("error", t.message ?: "Failed reading call log").put("calls", JSONArray())
        }
        return JSONObject().put("ok", true).put("calls", arr)
    }

    @SuppressLint("MissingPermission")
    fun performAction(context: Context, action: String, number: String = "", message: String = ""): JSONObject {
        val telecom = context.getSystemService(TelecomManager::class.java)
        return when (action) {
            "dial" -> {
                val clean = number.trim()
                if (clean.isEmpty()) return JSONObject().put("ok", false).put("error", "Phone number required")
                if (!hasCallPermission(context)) {
                    return JSONObject().put("ok", false).put("permissionRequired", "CALL_PHONE").put("error", "Grant Phone Call permission on Galaxy S25")
                }
                try {
                    val uri = Uri.fromParts("tel", clean, null)
                    if (telecom != null) {
                        telecom.placeCall(uri, Bundle())
                    } else {
                        context.startActivity(Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    ContinuityHub.sendEventToMac(
                        context,
                        "call_state",
                        JSONObject()
                            .put("state", "offhook")
                            .put("number", clean)
                            .put("displayName", SmsBridge.lookupContactName(context, clean))
                    )
                    JSONObject().put("ok", true)
                } catch (t: Throwable) {
                    JSONObject().put("ok", false).put("error", t.message ?: "Failed to place call")
                }
            }
            "answer" -> {
                if (!hasAnswerPermission(context)) {
                    return JSONObject().put("ok", false).put("permissionRequired", "ANSWER_PHONE_CALLS").put("error", "Grant Answer Phone Calls permission on Galaxy S25")
                }
                try {
                    @Suppress("DEPRECATION")
                    telecom?.acceptRingingCall()
                    JSONObject().put("ok", true)
                } catch (t: Throwable) {
                    JSONObject().put("ok", false).put("error", t.message ?: "Failed to answer call")
                }
            }
            "end" -> {
                if (!hasAnswerPermission(context)) {
                    return JSONObject().put("ok", false).put("permissionRequired", "ANSWER_PHONE_CALLS").put("error", "Grant Answer Phone Calls permission on Galaxy S25")
                }
                try {
                    @Suppress("DEPRECATION")
                    val ended = telecom?.endCall() ?: false
                    ContinuityHub.sendEventToMac(context, "call_state", JSONObject().put("state", "idle").put("number", "").put("displayName", ""))
                    JSONObject().put("ok", ended)
                } catch (t: Throwable) {
                    JSONObject().put("ok", false).put("error", t.message ?: "Failed to end call")
                }
            }
            "decline_sms" -> {
                if (number.isNotBlank() && message.isNotBlank()) {
                    SmsBridge.sendSms(context, number, message)
                }
                if (hasAnswerPermission(context)) {
                    try {
                        @Suppress("DEPRECATION")
                        telecom?.endCall()
                    } catch (_: Throwable) {
                    }
                }
                ContinuityHub.sendEventToMac(context, "call_state", JSONObject().put("state", "idle").put("number", "").put("displayName", ""))
                JSONObject().put("ok", true)
            }
            else -> JSONObject().put("ok", false).put("error", "Unknown call action: $action")
        }
    }
}
