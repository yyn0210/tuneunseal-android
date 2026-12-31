package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealDimens

/** Page horizontal padding: 16dp compact (<600dp), 24dp medium/expanded. */
@Composable
fun pageHorizontalPadding(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 600) {
        TuneUnsealDimens.screenPaddingMedium
    } else {
        TuneUnsealDimens.screenPaddingCompact
    }

/** Center a single-column list/content body with the 840dp content max width. */
@Composable
fun CenteredContent(
    modifier: Modifier = Modifier,
    maxWidth: Dp = TuneUnsealDimens.contentMaxWidth,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .fillMaxHeight(),
        ) {
            content()
        }
    }
}

/** Compact / medium / expanded width class derived from screen width. */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

@Composable
fun widthClass(): WidthClass {
    val width = LocalConfiguration.current.screenWidthDp
    return when {
        width >= 840 -> WidthClass.EXPANDED
        width >= 600 -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }
}

/** Album/search grid column sizing per baseline: 148dp / 160dp / 180dp min. */
@Composable
fun adaptiveGridCellSize(): Dp = when (widthClass()) {
    WidthClass.COMPACT -> 148.dp
    WidthClass.MEDIUM -> 160.dp
    WidthClass.EXPANDED -> 180.dp
}
