package ee.schimke.composeai.uibuilder.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ee.schimke.composeai.uibuilder.canvas.WffPreviewClockState

/**
 * A watch face editing canvas's own controls, Interactive or Ambient and the preview clock, in one
 * row that wraps on a narrow screen. [onHeight] hears the room they take, padding included, so the
 * canvas can start below them rather than draw the face under them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WffCanvasControls(
  ambient: Boolean,
  onAmbientChange: (Boolean) -> Unit,
  clock: WffPreviewClockState,
  onHeight: (Dp) -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  FlowRow(
    modifier.padding(8.dp).onSizeChanged {
      onHeight(with(density) { it.height.toDp() } + 16.dp)
    },
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    WffAmbientToggle(ambient = ambient, onAmbientChange = onAmbientChange)
    WffPreviewClockControls(clock)
  }
}
