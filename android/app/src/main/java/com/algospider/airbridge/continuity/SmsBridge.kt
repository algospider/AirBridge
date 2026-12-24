package com.algospider.airbridge.continuity

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

object SmsBridge {

    fun hasSmsRead(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasSmsSend(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasContacts(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun lookupContactName(context: Context, phoneNumber: String): String {
        if (!hasContacts(context) || phoneNumber.isBlank()) return phoneNumber
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty().ifBlank { phoneNumber } else phoneNumber
            } ?: phoneNumber
        } catch (_: Throwable) {
            phoneNumber
        }
    }

    fun listThreads(context: Context, limit: Int = 40): JSONObject {
        if (!hasSmsRead(context)) {
            return JSONObject()
                .put("ok", false)
                .put("permissionRequired", "READ_SMS")
                .put("error", "Grant SMS permission on Galaxy S25 to view and reply to texts")
                .put("threads", JSONArray())
        }
        val threads = LinkedHashMap<Long, SmsThreadItem>()
        val unreadCounts = HashMap<Long, Int>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ
        )
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                val tidIdx = c.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val readIdx = c.getColumnIndexOrThrow(Telephony.Sms.READ)
                var scanned = 0
                while (c.moveToNext() && scanned < 1000) {
                    scanned++
                    val tid = c.getLong(tidIdx)
                    val read = c.getInt(readIdx) == 1
                    if (!read) {
                        unreadCounts[tid] = (unreadCounts[tid] ?: 0) + 1
                    }
                    if (!threads.containsKey(tid) && threads.size < limit) {
                        val addr = c.getString(addrIdx).orEmpty()
                        val body = c.getString(bodyIdx).orEmpty()
                        val dateMs = c.getLong(dateIdx)
                        threads[tid] = SmsThreadItem(
                            threadId = tid,
                            address = addr,
                            displayName = lookupContactName(context, addr),
                            snippet = body,
                            dateMs = dateMs,
                            unreadCount = 0
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            return JSONObject().put("ok", false).put("error", t.message ?: "Failed reading SMS").put("threads", JSONArray())
        }

        val arr = JSONArray()
        for (item in threads.values) {
            arr.put(
                JSONObject()
                    .put("threadId", item.threadId)
                    .put("address", item.address)
                    .put("displayName", item.displayName)
                    .put("snippet", item.snippet)
                    .put("dateMs", item.dateMs)
                    .put("unreadCount", unreadCounts[item.threadId] ?: 0)
            )
        }
        return JSONObject().put("ok", true).put("threads", arr)
    }

    fun getMessages(context: Context, threadId: Long, limit: Int = 80): JSONObject {
        if (!hasSmsRead(context)) {
            return JSONObject().put("ok", false).put("permissionRequired", "READ_SMS").put("messages", JSONArray())
        }
        val list = ArrayList<SmsMessageItem>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE
        )
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                while (c.moveToNext() && list.size < limit) {
                    list.add(
                        SmsMessageItem(
                            id = c.getLong(idIdx),
                            threadId = threadId,
                            address = c.getString(addrIdx).orEmpty(),
                            body = c.getString(bodyIdx).orEmpty(),
                            dateMs = c.getLong(dateIdx),
                            type = c.getInt(typeIdx)
                        )
                    )
                }
            }
        } catch (t: Throwable) {
            return JSONObject().put("ok", false).put("error", t.message ?: "Failed reading messages").put("messages", JSONArray())
        }
        list.reverse()
        val arr = JSONArray()
        for (m in list) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("threadId", m.threadId)
                    .put("address", m.address)
                    .put("body", m.body)
                    .put("dateMs", m.dateMs)
                    .put("type", m.type)
            )
        }
        return JSONObject().put("ok", true).put("threadId", threadId).put("messages", arr)
    }

    fun sendSms(context: Context, address: String, body: String): JSONObject {
        if (!hasSmsSend(context)) {
            return JSONObject()
                .put("ok", false)
                .put("permissionRequired", "SEND_SMS")
                .put("error", "Grant SMS Send permission on Galaxy S25")
        }
        val cleanAddr = address.trim()
        val cleanBody = body.trim()
        if (cleanAddr.isEmpty() || cleanBody.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Recipient and message required")
        }
        return try {
            val mgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = mgr.divideMessage(cleanBody)
            if (parts.size > 1) {
                mgr.sendMultipartTextMessage(cleanAddr, null, parts, null, null)
            } else {
                mgr.sendTextMessage(cleanAddr, null, cleanBody, null, null)
            }
            ContinuityHub.sendEventToMac(
                context,
                "sms_received",
                JSONObject()
                    .put("address", cleanAddr)
                    .put("displayName", lookupContactName(context, cleanAddr))
                    .put("body", cleanBody)
                    .put("type", 2)
                    .put("dateMs", System.currentTimeMillis())
            )
            JSONObject().put("ok", true)
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", t.message ?: "Failed to send SMS")
        }
    }

    fun searchContacts(context: Context, query: String, limit: Int = 40): JSONObject {
        if (!hasContacts(context)) {
            return JSONObject()
                .put("ok", false)
                .put("permissionRequired", "READ_CONTACTS")
                .put("error", "Grant Contacts permission on Galaxy S25")
                .put("contacts", JSONArray())
        }
        val q = query.trim().lowercase()
        val seen = HashSet<String>()
        val arr = JSONArray()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                val nameIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext() && arr.length() < limit) {
                    val name = c.getString(nameIdx).orEmpty().trim()
                    val num = c.getString(numIdx).orEmpty().trim()
                    if (num.isEmpty()) continue
                    if (q.isNotEmpty() && !name.lowercase().contains(q) && !num.contains(q)) continue
                    val norm = num.replace(Regex("[\\s()-]"), "")
                    if (!seen.add("$name|$norm")) continue
                    arr.put(JSONObject().put("name", name).put("number", num))
                }
            }
        } catch (t: Throwable) {
            return JSONObject().put("ok", false).put("error", t.message ?: "Failed reading contacts").put("contacts", JSONArray())
        }
        return JSONObject().put("ok", true).put("contacts", arr)
    }

    fun createSmsObserver(context: Context): ContentObserver {
        val appCtx = context.applicationContext
        var lastId = -1L
        return object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (!hasSmsRead(appCtx)) return
                try {
                    appCtx.contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                        null,
                        null,
                        "${Telephony.Sms.DATE} DESC"
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val id = c.getLong(0)
                            if (id != lastId) {
                                lastId = id
                                val addr = c.getString(2).orEmpty()
                                ContinuityHub.sendEventToMac(
                                    appCtx,
                                    "sms_received",
                                    JSONObject()
                                        .put("id", id)
                                        .put("threadId", c.getLong(1))
                                        .put("address", addr)
                                        .put("displayName", lookupContactName(appCtx, addr))
                                        .put("body", c.getString(3).orEmpty())
                                        .put("dateMs", c.getLong(4))
                                        .put("type", c.getInt(5))
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }
}
