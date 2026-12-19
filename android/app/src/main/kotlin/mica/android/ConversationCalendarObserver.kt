package mica.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Recalculate once for the whole conversation, only while it is in the foreground. */
@Composable
internal fun rememberConversationCalendar(visible: Boolean): ConversationCalendar {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var calendar by remember { mutableStateOf(ConversationCalendar.at(Instant.now(), ZoneId.systemDefault())) }
    var clockSignal by remember { mutableIntStateOf(0) }

    if (visible) DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Even a same-day clock change must restart the wait for the next local midnight.
                clockSignal++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        onDispose { context.unregisterReceiver(receiver) }
    }

    LaunchedEffect(lifecycle, visible, clockSignal) {
        if (!visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val now = Instant.now()
                val next = ConversationCalendar.at(now, ZoneId.systemDefault())
                calendar = next
                delay(next.millisUntilNextDay(now))
            }
        }
    }
    return calendar
}
