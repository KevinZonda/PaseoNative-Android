package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// A generic path over a translating drawer can upload a full-height mask every
// frame, including separate masks for the dock backdrop and highlighted rows.
// Use native round rects with the same diagonal inset as COUI's 2.5 superellipse.
internal object DrawerClips {
    private fun rounded(radius: Dp) =
        RoundedCornerShape(radius * .826724f) // (1 - 0.5^(1/2.5)) / (1 - sqrt(0.5))

    val panel = rounded(26.dp)
    val workspace = rounded(12.dp)
    val session = rounded(10.dp)
    val file = rounded(14.dp)
}
