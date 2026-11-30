package cyou.rime.telemetry.collector.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cyou.rime.telemetry.collector.AppUpdate

/** The newer release's tag while one is out ([AppUpdate]), else null. */
@Composable
fun updateReady(): String? = AppUpdate.ready(LocalContext.current).collectAsState().value

/** A quiet line at the bottom of Today while a newer release is out; tapping it opens the update. */
@Composable
fun UpdateRow() {
    val context = LocalContext.current
    val tag = updateReady() ?: return
    Row(Modifier.tapRow("Update ready: $tag") { AppUpdate.open(context, tag) }.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Small("Update ready: $tag")
    }
}
