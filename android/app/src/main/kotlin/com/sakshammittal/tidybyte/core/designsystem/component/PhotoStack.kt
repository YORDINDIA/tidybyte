package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R

/** Decorative prints use the bundled demo image. They never read the user's library. */
@Composable
internal fun PhotoStack(width: Dp) {
    Box(Modifier.size(width, width * 0.88f).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(width * 0.11f)
        val frame = Modifier.size(width * 0.56f, width * 0.71f)
            .shadow(3.dp, shape).background(Color.White).padding(width * 0.03f)
            .clip(RoundedCornerShape(width * 0.08f))
        Image(
            painterResource(R.drawable.landscape), null,
            Modifier.offset(x = -width * 0.16f, y = -width * 0.04f).rotate(-13f).then(frame),
            contentScale = ContentScale.Crop,
        )
        Image(
            painterResource(R.drawable.swipe_demo_photo), null,
            Modifier.offset(x = width * 0.14f, y = width * 0.04f).rotate(10f).then(frame),
            contentScale = ContentScale.Crop,
        )
    }
}
