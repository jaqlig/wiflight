package io.github.jaqlig.wiflight

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Log changes recompose this card, leaving the controls and automation state alone. */
@Composable
internal fun ActivityLogHeader(store: FlightStore, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val logs by store.logs.collectAsStateWithLifecycle()
    Section {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.section_activity), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { store.clearLog(); onExpandedChange(false) }) { Text(stringResource(R.string.action_clear)) }
        }
        Text(
            stringResource(if (logs.isEmpty()) R.string.activity_empty else R.string.activity_non_empty),
            style = MaterialTheme.typography.bodySmall,
        )
        if (logs.isNotEmpty()) TextButton(onClick = { onExpandedChange(!expanded) }) {
            Text(stringResource(if (expanded) R.string.action_hide_logs else R.string.action_show_logs, logs.size))
        }
    }
}
