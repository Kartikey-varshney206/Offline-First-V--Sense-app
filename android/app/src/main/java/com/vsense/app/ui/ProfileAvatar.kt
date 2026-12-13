package com.vsense.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.vsense.app.R

/** Original artwork, not Snapchat assets. Automatically assigned; no customization or photo upload. */
@Composable
fun ProfileAvatar(id: String, size: Int = 64) {
    val portraits = listOf(R.drawable.avatar_aarav, R.drawable.avatar_meera, R.drawable.avatar_rohan, R.drawable.avatar_priya, R.drawable.avatar_dad)
    val fixed = mapOf("aarav" to 0, "meera" to 1, "rohan" to 2, "priya" to 3, "dad" to 4, "admin" to 2)
    val seed = id.hashCode().toLong().let { if (it < 0) -it else it }
    val index = fixed[id] ?: (seed % portraits.size).toInt()
    val ring = Color.hsl((seed % 360).toFloat(), 0.45f, 0.60f)
    Image(painterResource(portraits[index]), "Assigned illustrated profile avatar", contentScale = ContentScale.Crop,
        modifier = Modifier.size(size.dp).clip(CircleShape).background(VC.card).border(2.dp, ring, CircleShape))
}
