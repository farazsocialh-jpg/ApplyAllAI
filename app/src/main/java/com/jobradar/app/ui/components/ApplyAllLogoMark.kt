package com.jobradar.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.jobradar.app.R
import com.jobradar.app.ui.theme.MatteCarbon

private val PlateBorder = Color(0xFF262629)

/**
 * Reusable ApplyAllAI brand mark: the adaptive-icon foreground on a matte
 * carbon squircle with a hairline border. Used by the startup screen and by
 * in-app brand headers.
 */
@Composable
fun ApplyAllLogoMark(
    modifier: Modifier = Modifier,
    border: Boolean = true,
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier
            .clip(shape)
            .background(MatteCarbon)
            .then(if (border) Modifier.border(BorderStroke(1.dp, PlateBorder), shape) else Modifier),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = "ApplyAllAI",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(2.dp),
        )
    }
}
