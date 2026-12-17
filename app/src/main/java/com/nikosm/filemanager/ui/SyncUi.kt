package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nikosm.filemanager.sync.ConflictPolicy
import kotlin.math.abs
import kotlin.math.roundToInt

/** Choices for the "every X" schedule slider, in minutes (15 minutes … one day). */
val INTERVAL_OPTIONS = listOf(15, 30, 60, 120, 180, 240, 360, 480, 720, 1080, 1440)

fun intervalText(minutes: Int): String = when {
    minutes < 60 -> "every $minutes minutes"
    minutes == 60 -> Tr.t("every hour")
    minutes % 60 == 0 && minutes < 1440 -> "every ${minutes / 60} hours"
    minutes == 1440 -> Tr.t("every day")
    else -> "every $minutes minutes"
}

fun nearestIntervalIndex(options: List<Int>, minutes: Int): Int {
    var best = 0
    for (i in options.indices) {
        if (abs(options[i] - minutes) < abs(options[best] - minutes)) best = i
    }
    return best
}

/**
 * A discrete slider over [INTERVAL_OPTIONS]: drag to pick how often a scheduled sync runs.
 * [onChange] is called once, when the drag ends, with the chosen number of minutes.
 */
@Composable
fun IntervalSlider(minutes: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val options = INTERVAL_OPTIONS
    val settledIndex = remember(minutes) { nearestIntervalIndex(options, minutes) }
    var dragIndex by remember(minutes) { mutableStateOf<Float?>(null) }
    val shownIndex = dragIndex ?: settledIndex.toFloat()
    val shown = options[shownIndex.roundToInt().coerceIn(0, options.lastIndex)]
    Column(modifier.fillMaxWidth()) {
        Text(
            intervalText(shown).replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = shownIndex,
            onValueChange = { dragIndex = it },
            onValueChangeFinished = {
                val i = (dragIndex ?: settledIndex.toFloat()).roundToInt().coerceIn(0, options.lastIndex)
                dragIndex = null
                onChange(options[i])
            },
            valueRange = 0f..(options.size - 1).toFloat(),
            steps = options.size - 2,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Tr.t("15 min"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(Tr.t("1 day"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun ConflictPolicy.label(): String = when (this) {
    ConflictPolicy.NEWER -> Tr.t("newer file wins")
    ConflictPolicy.KEEP_BOTH -> Tr.t("keep both (rename)")
    ConflictPolicy.ASK -> Tr.t("ask me")
}

fun ConflictPolicy.hint(): String = when (this) {
    ConflictPolicy.NEWER ->
        Tr.t("The version with the newer modified time is copied over the other side. ") +
            Tr.t("If the times are equal, both are kept.")
    ConflictPolicy.KEEP_BOTH ->
        Tr.t("Nothing is lost: the server's copy is renamed to '<name> (conflict <time>)' ") +
            Tr.t("and both sides end up with both files.")
    ConflictPolicy.ASK ->
        Tr.t("Nothing is changed automatically: the pair screen lists the file and you choose ") +
            Tr.t("keep local, keep remote or keep both.")
}
