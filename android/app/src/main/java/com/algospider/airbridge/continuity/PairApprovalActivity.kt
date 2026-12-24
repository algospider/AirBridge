package com.algospider.airbridge.continuity

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.R
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.AtmosphericGlassBackdrop
import com.algospider.airbridge.ui.theme.frostedGlass
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class WirelessPairSession(
    val id: String,
    val macName: String,
    val code: String,
    val createdAtMs: Long,
    @Volatile var approved: Boolean? = null
)

object WirelessPairManager {
    private val sessions = ConcurrentHashMap<String, WirelessPairSession>()
    @Volatile
    private var lastRequestAtMs: Long = 0L

    fun createRequest(context: Context, macName: String, code: String): Pair<WirelessPairSession?, String?> {
        val now = System.currentTimeMillis()
        if (now - lastRequestAtMs < 1500L && sessions.size >= 5) {
            return null to "Too many pairing requests — wait a moment"
        }
        lastRequestAtMs = now
        sessions.entries.removeIf { now - it.value.createdAtMs > 120_000L }

        val cleanCode = code.trim().take(12).ifEmpty { "%06d".format((100000..999999).random()) }
        val cleanMac = macName.trim().take(64).ifEmpty { "Mac" }
        val session = WirelessPairSession(
            id = UUID.randomUUID().toString(),
            macName = cleanMac,
            code = cleanCode,
            createdAtMs = now
        )
        sessions[session.id] = session

        val intent = Intent(context, PairApprovalActivity::class.java)
            .putExtra(EXTRA_PAIR_ID, session.id)
            .putExtra(EXTRA_MAC_NAME, cleanMac)
            .putExtra(EXTRA_CODE, cleanCode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        try {
            val pi = PendingIntent.getActivity(
                context, 93, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(context, AirBridgeApp.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_bridge_tile)
                .setContentTitle("Wireless Pair Request ($cleanCode)")
                .setContentText("Allow $cleanMac to connect over Wi-Fi?")
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(8794, notif)
        } catch (_: Throwable) {
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
        return session to null
    }

    fun resolve(id: String, allow: Boolean) {
        sessions[id]?.approved = allow
    }

    fun pollStatus(context: Context, id: String): Triple<String, String?, String?> {
        val sess = sessions[id] ?: return Triple("expired", null, "Request expired")
        if (System.currentTimeMillis() - sess.createdAtMs > 120_000L) {
            sessions.remove(id)
            return Triple("expired", null, "Request expired")
        }
        return when (sess.approved) {
            null -> Triple("pending", null, null)
            false -> {
                sessions.remove(id)
                Triple("rejected", null, "Denied on Galaxy S25")
            }
            true -> {
                val token = BridgeConfig.getOrCreateToken(context)
                sessions.remove(id)
                Triple("approved", token, null)
            }
        }
    }

    const val EXTRA_PAIR_ID = "pairId"
    const val EXTRA_MAC_NAME = "macName"
    const val EXTRA_CODE = "code"
}

class PairApprovalActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pairId = intent?.getStringExtra(WirelessPairManager.EXTRA_PAIR_ID).orEmpty()
        val macName = intent?.getStringExtra(WirelessPairManager.EXTRA_MAC_NAME) ?: "Mac"
        val code = intent?.getStringExtra(WirelessPairManager.EXTRA_CODE) ?: "000000"

        setContent {
            AtmosphericGlassBackdrop {
                Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .frostedGlass(RoundedCornerShape(22.dp), fill = AirGlassTokens.GlassFillElevated, topGlowRadiusDp = 22.dp)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Wireless Mac Pairing", color = AirGlassTokens.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(macName, color = AirGlassTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = code,
                            color = AirGlassTokens.Live,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .background(AirGlassTokens.GlassFillSubtle, RoundedCornerShape(12.dp))
                                .padding(horizontal = 18.dp, vertical = 8.dp)
                        )
                        Text(
                            "Confirm this 6-digit code matches the code on your Mac. No USB cable needed.",
                            color = AirGlassTokens.TextSecondary,
                            fontSize = 12.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassActionPill("Allow Pair", primary = true) {
                                WirelessPairManager.resolve(pairId, true)
                                getSystemService(NotificationManager::class.java)?.cancel(8794)
                                finish()
                            }
                            GlassActionPill("Deny", primary = false) {
                                WirelessPairManager.resolve(pairId, false)
                                getSystemService(NotificationManager::class.java)?.cancel(8794)
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }
}
