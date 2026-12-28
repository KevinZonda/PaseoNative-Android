package com.kevinzonda.paseo.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.kevinzonda.paseo.R

// The launcher masks these layers itself. Only the in-app icon needs rounded corners.
@Composable
internal fun PaseoLogo(modifier: Modifier, contentDescription: String? = null) {
    Image(
        painter = painterResource(R.drawable.logo),
        contentDescription = contentDescription,
        modifier = modifier.clip(RoundedCornerShape(24)).paint(
            painterResource(R.drawable.logo_background),
            sizeToIntrinsics = false,
            contentScale = ContentScale.FillBounds,
        ),
    )
}
