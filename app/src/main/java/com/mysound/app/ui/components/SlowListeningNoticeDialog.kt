package com.mysound.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.mysound.app.util.SlowListeningNotice

/** Message d'information quand l'écoute rapide ne marche plus (voir SlowListeningNotice). */
@Composable
fun SlowListeningNoticeHost() {
    val visible by SlowListeningNotice.visible.collectAsState()
    if (!visible) return
    AlertDialog(
        onDismissRequest = { SlowListeningNotice.dismiss() },
        confirmButton = {
            TextButton(onClick = { SlowListeningNotice.dismiss() }) { Text("OK") }
        },
        title = { Text("Écoute un peu plus lente") },
        text = {
            Text(
                "YouTube a changé quelque chose de son côté : l'écoute rapide ne fonctionne " +
                    "plus pour le moment.\n\nPas d'inquiétude, l'appli continue de marcher " +
                    "normalement : lancer une musique prend juste quelques secondes de plus. " +
                    "Une prochaine mise à jour de MySound remettra l'écoute rapide."
            )
        }
    )
}
