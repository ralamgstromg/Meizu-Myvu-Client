package com.myvu.client.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.myvu.client.R
import com.myvu.client.app.feature.Trackpad
import com.myvu.client.service.ConnectionManager
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

class TrackpadActivity : AppCompatActivity() {

    private var service: MyvuService? = null
    private var bound: Boolean = false
    private var padStarted: Boolean = false
    private var stateJob: Job? = null
    private var vibrator: Vibrator? = null

    private var connectionState by mutableStateOf(ConnectionState.IDLE)
    private var gestureFeedback by mutableStateOf<String?>(null)
    private var disconnectedWarning by mutableStateOf(false)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val s = (binder as MyvuService.LocalBinder).getService()
            service = s
            bound = true
            val conn = s.connection()
            if (conn != null) {
                observeConnectionState(conn)
                connectionState = conn.state()
                if (conn.state() == ConnectionState.READY) {
                    conn.wakeRelay()
                    startPad()
                }
            } else {
                connectionState = ConnectionState.IDLE
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            bound = false
            stateJob?.cancel()
            stateJob = null
            stopPad()
            connectionState = ConnectionState.IDLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

        setContent {
            MyvuTheme {
                TrackpadScreen(
                    state = connectionState,
                    gestureFeedback = gestureFeedback,
                    disconnectedWarning = disconnectedWarning,
                    onClearFeedback = { gestureFeedback = null; disconnectedWarning = false },
                    onBack = { finish() },
                    onTap = ::handleTap,
                    onDoubleTap = ::handleDoubleTap,
                    onLongPress = ::handleLongPress,
                    onSwipe = ::handleSwipe
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, MyvuService::class.java), serviceConnection, 0)
    }

    override fun onStop() {
        super.onStop()
        stateJob?.cancel()
        stateJob = null
        stopPad()
        if (bound) {
            unbindService(serviceConnection)
            bound = false
        }
    }

    private fun observeConnectionState(conn: ConnectionManager) {
        stateJob?.cancel()
        stateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                conn.stateFlow.collect { state ->
                    connectionState = state
                    if (state == ConnectionState.READY) {
                        disconnectedWarning = false
                        conn.wakeRelay()
                        startPad()
                    } else {
                        stopPad()
                    }
                }
            }
        }
    }

    private fun connected(): Boolean = bound && service?.connection()?.state() == ConnectionState.READY

    private fun startPad() {
        if (padStarted || !connected()) return
        val conn = service?.connection() ?: return
        conn.wakeRelay()
        conn.trackpadStart()
        padStarted = true
    }

    private fun stopPad() {
        if (!padStarted) return
        service?.connection()?.trackpadStop()
        padStarted = false
    }

    private fun guard(): Boolean {
        if (connected()) return true
        connectionState = service?.connection()?.state() ?: ConnectionState.IDLE
        disconnectedWarning = true
        tick(45L)
        return false
    }

    private fun tick(ms: Long = 18L) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun handleTap() {
        if (!guard()) return
        tick()
        gestureFeedback = "Toque (Seleccionar)"
        service?.connection()?.trackpadClick()
    }

    private fun handleDoubleTap() {
        if (!guard()) return
        tick()
        gestureFeedback = "Doble toque"
        service?.connection()?.trackpadDoubleClick()
    }

    private fun handleLongPress() {
        if (!guard()) return
        tick()
        gestureFeedback = "Pulsación larga"
        service?.connection()?.trackpadLongPress()
    }

    private fun handleSwipe(
        direction: Int,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        speedX: Float,
        speedY: Float
    ) {
        if (!guard()) return
        tick()
        gestureFeedback = when (direction) {
            Trackpad.SWIPE_RIGHT -> "Deslizar derecha"
            Trackpad.SWIPE_LEFT -> "Deslizar izquierda"
            Trackpad.SWIPE_UP -> "Deslizar arriba"
            Trackpad.SWIPE_DOWN -> "Deslizar abajo"
            else -> "Deslizar"
        }
        service?.connection()?.trackpadSwipe(direction, startX, startY, endX, endY, speedX, speedY)
    }
}

@Composable
private fun TrackpadScreen(
    state: ConnectionState,
    gestureFeedback: String?,
    disconnectedWarning: Boolean,
    onClearFeedback: () -> Unit,
    onBack: () -> Unit,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit,
    onSwipe: (Int, Float, Float, Float, Float, Float, Float) -> Unit
) {
    val sem = MyvuTheme.colors
    val defaultHint = stringResource(R.string.trackpad_gesture_hint)

    LaunchedEffect(gestureFeedback, disconnectedWarning) {
        if (gestureFeedback != null || disconnectedWarning) {
            delay(1300L)
            onClearFeedback()
        }
    }

    val (statusText, statusColor) = when {
        disconnectedWarning -> stringResource(R.string.trackpad_status_require_connection) to MaterialTheme.colorScheme.error
        state == ConnectionState.READY -> stringResource(R.string.trackpad_status_connected) to sem.success
        state == ConnectionState.FAILED -> stringResource(R.string.trackpad_status_failed) to MaterialTheme.colorScheme.error
        state == ConnectionState.IDLE -> stringResource(R.string.trackpad_status_not_connected) to MaterialTheme.colorScheme.onSurfaceVariant
        else -> stringResource(R.string.trackpad_status_connecting) to sem.warning
    }

    Scaffold(
        topBar = {
            MyvuTopBar(
                title = "Trackpad táctil",
                subtitle = "Control remoto de las gafas",
                onBack = onBack,
                actions = {
                    StatusPill(
                        label = if (state == ConnectionState.READY) "Listo" else statusText.take(14),
                        dotColor = statusColor,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = gestureFeedback ?: defaultHint,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (gestureFeedback != null) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (gestureFeedback != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            TrackpadSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                accentColor = MaterialTheme.colorScheme.primary,
                dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                surfaceColor = MaterialTheme.colorScheme.surface,
                borderColor = if (state == ConnectionState.READY) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.outline,
                onTap = onTap,
                onDoubleTap = onDoubleTap,
                onLongPress = onLongPress,
                onSwipe = onSwipe
            )

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}

@Composable
private fun TrackpadSurface(
    modifier: Modifier = Modifier,
    accentColor: Color,
    dotColor: Color,
    surfaceColor: Color,
    borderColor: Color,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit,
    onSwipe: (Int, Float, Float, Float, Float, Float, Float) -> Unit
) {
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 64.dp.toPx() }
    val dotGapPx = with(density) { 26.dp.toPx() }
    val dotRadiusPx = with(density) { 1.6.dp.toPx() }
    val touchRadiusPx = with(density) { 26.dp.toPx() }

    var startOffset by remember { mutableStateOf<Offset?>(null) }
    var currentOffset by remember { mutableStateOf<Offset?>(null) }
    var dragStartMs by remember { mutableStateOf(0L) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .border(1.5.dp, borderColor, RoundedCornerShape(22.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { onDoubleTap() },
                    onLongPress = { onLongPress() }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        startOffset = offset
                        currentOffset = offset
                        dragStartMs = System.currentTimeMillis()
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        currentOffset = change.position
                    },
                    onDragCancel = {
                        startOffset = null
                        currentOffset = null
                    },
                    onDragEnd = {
                        val s = startOffset
                        val e = currentOffset
                        if (s != null && e != null) {
                            val dx = e.x - s.x
                            val dy = e.y - s.y
                            if (abs(dx) >= swipeThresholdPx || abs(dy) >= swipeThresholdPx) {
                                val dur = (System.currentTimeMillis() - dragStartMs).coerceAtLeast(1L)
                                val dir = if (abs(dx) > abs(dy)) {
                                    if (dx > 0) Trackpad.SWIPE_RIGHT else Trackpad.SWIPE_LEFT
                                } else {
                                    if (dy > 0) Trackpad.SWIPE_DOWN else Trackpad.SWIPE_UP
                                }
                                onSwipe(dir, s.x, s.y, e.x, e.y, dx / dur, dy / dur)
                            }
                        }
                        startOffset = null
                        currentOffset = null
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = surfaceColor)

            var y = dotGapPx
            while (y < size.height) {
                var x = dotGapPx
                while (x < size.width) {
                    drawCircle(color = dotColor, radius = dotRadiusPx, center = Offset(x, y))
                    x += dotGapPx
                }
                y += dotGapPx
            }

            val cur = currentOffset
            val st = startOffset
            if (cur != null) {
                if (st != null) {
                    drawLine(
                        color = accentColor.copy(alpha = 0.45f),
                        start = st,
                        end = cur,
                        strokeWidth = 3f * density.density,
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(color = accentColor.copy(alpha = 0.16f), radius = touchRadiusPx, center = cur)
                drawCircle(
                    color = accentColor.copy(alpha = 0.65f),
                    radius = touchRadiusPx,
                    center = cur,
                    style = Stroke(width = 2f * density.density)
                )
                drawCircle(color = accentColor, radius = 4f * density.density, center = cur)
            }
        }
    }
}
