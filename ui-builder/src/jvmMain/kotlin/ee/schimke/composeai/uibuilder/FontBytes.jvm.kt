package ee.schimke.composeai.uibuilder

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font

internal actual fun fontFamilyOf(identity: String, bytes: ByteArray): FontFamily? = runCatching {
  FontFamily(Font(identity, bytes))
}
  .getOrNull()
