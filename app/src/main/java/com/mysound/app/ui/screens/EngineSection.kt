package com.mysound.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysound.app.MySoundApplication
import com.mysound.app.ui.theme.BlueAccent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Carte « Moteur YouTube » des Paramètres : version de yt-dlp, date de la dernière vérification, et
 * raison de l'échec si les mises à jour ne passent plus.
 */
@Composable
fun EngineSection() {
    val youTube = (LocalContext.current.applicationContext as MySoundApplication).youTube
    val status by youTube.updateStatus.collectAsState()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF242424),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Default.Autorenew, contentDescription = null, tint = BlueAccent)
                Spacer(modifier = Modifier.width(12.dp))
                Text("Moteur YouTube", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "C'est yt-dlp qui va chercher la musique. Il se met à jour tout seul, sans " +
                        "nouvelle version de MySound.",
                color = Color.Gray,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text("Version : ${status.version ?: "en préparation…"}", fontSize = 14.sp)
            Text("Dernière vérification : ${dateOf(status.lastSuccessAt)}", fontSize = 14.sp)
            status.error?.let {
                Text("Mise à jour impossible : $it", color = Color(0xFFEF5350), fontSize = 13.sp)
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(onClick = { youTube.updateNow() }, enabled = !status.isBusy) {
                if (status.isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Vérifier maintenant")
                }
            }
        }
    }
}

private fun dateOf(time: Long): String =
    if (time == 0L) "jamais" else SimpleDateFormat("d MMM yyyy, HH:mm", Locale.FRANCE).format(Date(time))
