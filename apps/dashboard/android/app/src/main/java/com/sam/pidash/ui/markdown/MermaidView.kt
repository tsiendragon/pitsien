package com.sam.pidash.ui.markdown

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.sam.pidash.ui.common.ImageViewerDialog

internal val LocalMermaidRenderer = compositionLocalOf<MermaidRenderer?> { null }

@Composable
internal fun MermaidView(source: String, style: TextStyle, fallback: @Composable () -> Unit) {
    val renderer = LocalMermaidRenderer.current ?: return fallback()
    val density = LocalDensity.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val request = MermaidRequest(source, dark, density.density, with(density) { style.fontSize.toPx() })
    // Streaming edits must not show the previous diagram while the new source is pending.
    key(renderer, request) {
        val result = remember { renderer.render(request) }
        val layout by result.collectAsState()
        val bitmap = (layout as? MermaidLayout.Ready)?.bitmap
        if (bitmap == null) {
            fallback()
        } else {
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            var open by remember { mutableStateOf(false) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Bound the viewport, not the painter. Even a tall graph must fit inside
                // its row instead of overflowing a forced width and covering adjacent text.
                val height = (maxWidth * (image.height.toFloat() / image.width)).coerceIn(48.dp, 600.dp)
                Image(
                    bitmap = image,
                    contentDescription = source,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(height).clickable { open = true },
                )
            }
            if (open) ImageViewerDialog(image) { open = false }
        }
    }
}
