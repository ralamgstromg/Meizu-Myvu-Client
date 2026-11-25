package com.myvu.client.ui.panel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.myvu.client.R
import kotlinx.coroutines.delay

/** Pantalla completa del asistente de emparejamiento: anillos mientras busca, aviso de éxito o de fallo con reintento. */
@Composable
fun PairingOverlay(
    phase: PairingPhase,
    deviceLabel: String,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDone: () -> Unit
) {
    // Al conectar se cierra solo; el botón "Listo" cubre el caso de querer cerrar antes.
    if (phase == PairingPhase.SUCCESS) LaunchedEffect(Unit) { delay(1200); onDone() }

    val (title, subtitle) = when (phase) {
        PairingPhase.FOUND -> "Gafas encontradas" to deviceLabel
        PairingPhase.ALMOST -> "Casi listo" to deviceLabel
        PairingPhase.SUCCESS -> "Conectado" to "Explora tu mundo AR"
        PairingPhase.FAILED -> "No se pudo conectar" to "Las gafas no respondieron. Comprueba que estén encendidas y que ningún otro teléfono esté conectado."
        else -> "Buscando tus gafas" to "Asegúrate de que estén encendidas y cerca"
    }
    val searching = phase == PairingPhase.SEARCHING || phase == PairingPhase.FOUND || phase == PairingPhase.ALMOST

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).clickable(enabled = false) {},
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(32.dp)) {
            Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
                if (searching) Rings(MaterialTheme.colorScheme.primary)
                Image(
                    painterResource(R.drawable.ic_glasses), contentDescription = null,
                    modifier = Modifier.size(72.dp).alpha(if (phase == PairingPhase.SUCCESS || phase == PairingPhase.FOUND) 1f else 0.6f)
                )
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (phase) {
                    PairingPhase.SUCCESS -> Button(onClick = onDone) { Text("Listo") }
                    PairingPhase.FAILED -> {
                        OutlinedButton(onClick = onCancel) { Text("Cancelar") }
                        Button(onClick = onRetry) { Text("Reintentar") }
                    }
                    else -> OutlinedButton(onClick = onCancel) { Text("Cancelar") }
                }
            }
        }
    }
}

/** Tres anillos que se expanden y desvanecen, desfasados. */
@Composable
private fun Rings(color: Color) {
    val transition = rememberInfiniteTransition(label = "rings")
    val progress = (0 until 3).map { i ->
        transition.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2000, delayMillis = i * 650, easing = LinearEasing), RepeatMode.Restart),
            label = "ring$i"
        )
    }
    Canvas(Modifier.fillMaxSize()) {
        val maxRadius = size.minDimension / 2
        progress.forEach { p ->
            val t = p.value
            drawCircle(
                color = color.copy(alpha = 0.7f * (1f - t)),
                radius = maxRadius * (0.35f + 0.65f * t),
                center = Offset(size.width / 2, size.height / 2),
                style = Stroke(width = 3.dp.toPx())
            )
        }
    }
}
