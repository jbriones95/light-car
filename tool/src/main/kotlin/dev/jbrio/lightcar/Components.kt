package dev.jbrio.lightcar

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarButton
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/**
 * Standard Light Car page: a top bar and a scrollable body. Every screen uses
 * this so long content can never be clipped on the 1080x1240 Light Phone III.
 *
 * [onBack] renders the LightOS back chevron in the top bar. LightOS does not
 * draw a back bar for tools, so each non-root screen supplies its own.
 */
@Composable
fun LightScreenScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    rightButton: LightTopBarButton? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LightThemeTokens.colors.background),
    ) {
        LightTopBar(
            leftButton = onBack?.let { back ->
                LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = back)
            },
            center = LightTopBarCenter.Text(title),
            rightButton = rightButton,
        )
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
            content = content,
        )
        bottomBar?.invoke()
    }
}

@Composable
fun LightMenuRow(
    title: String,
    icon: LightIconConfiguration? = null,
    detail: String? = null,
    showArrow: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 1f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            LightIcon(
                icon = icon,
                size = 2f,
                modifier = Modifier.padding(end = 1f.gridUnitsAsDp()),
                contentDescription = null,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            LightText(text = title.uppercase(), variant = LightTextVariant.Copy)
            if (!detail.isNullOrBlank()) {
                LightText(
                    text = detail,
                    variant = LightTextVariant.Fine,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.15f.verticalGridUnitsAsDp()),
                )
            }
        }
        if (showArrow) {
            LightIcon(icon = LightIcons.ARROW_RIGHT, size = 1f, contentDescription = null)
        }
    }
}

/** Non-interactive row for a status or setting that is currently fixed. */
@Composable
fun LightInfoRow(
    title: String,
    icon: LightIconConfiguration? = null,
    detail: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            LightIcon(
                icon = icon,
                size = 2f,
                modifier = Modifier.padding(end = 1f.gridUnitsAsDp()),
                contentDescription = null,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            LightText(text = title.uppercase(), variant = LightTextVariant.Copy)
            if (!detail.isNullOrBlank()) {
                LightText(
                    text = detail,
                    variant = LightTextVariant.Fine,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.15f.verticalGridUnitsAsDp()),
                )
            }
        }
    }
}

@Composable
fun LightRule(modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(LightThemeTokens.colors.content.copy(alpha = 0.25f)),
    )
}

/** Prominent primary action row for the Home screen's main next step. */
@Composable
fun LightActionRow(
    title: String,
    detail: String?,
    icon: LightIconConfiguration,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 1.25f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LightIcon(
            icon = icon,
            size = 3f,
            modifier = Modifier.padding(end = 1f.gridUnitsAsDp()),
            contentDescription = null,
        )
        Column(modifier = Modifier.weight(1f)) {
            LightText(text = title, variant = LightTextVariant.Heading)
            if (!detail.isNullOrBlank()) {
                LightText(
                    text = detail,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                )
            }
        }
        LightIcon(icon = LightIcons.ARROW_RIGHT, size = 2f, contentDescription = null)
    }
}

/**
 * Full-screen pager using the same gesture as LightOS's own launcher: a
 * vertical drag with enough velocity moves one page. Content is addressed by
 * index so callers can keep the page state with `rememberSaveable`.
 */
@Composable
fun LightPager(
    pageCount: Int,
    page: Int,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Int) -> Unit,
) {
    Column(
        modifier = modifier.draggable(
            orientation = Orientation.Vertical,
            state = rememberDraggableState {},
            onDragStopped = { velocity ->
                when {
                    velocity < -200f && page < pageCount - 1 -> onPageChange(page + 1)
                    velocity > 200f && page > 0 -> onPageChange(page - 1)
                }
            },
        ),
    ) {
        Box(modifier = Modifier.weight(1f)) { content(page) }
        if (pageCount > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 0.75f.verticalGridUnitsAsDp()),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (page > 0) {
                    LightIcon(
                        icon = LightIcons.DOWN,
                        size = 1f,
                        modifier = Modifier.padding(end = 0.5f.gridUnitsAsDp()),
                        contentDescription = "Previous page",
                    )
                }
                repeat(pageCount) { index ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 0.25f.gridUnitsAsDp())
                            .size(0.4f.gridUnitsAsDp())
                            .background(
                                color = LightThemeTokens.colors.content.copy(
                                    alpha = if (index == page) 1f else 0.3f,
                                ),
                                shape = CircleShape,
                            ),
                    )
                }
                if (page < pageCount - 1) {
                    LightIcon(
                        icon = LightIcons.UP,
                        size = 1f,
                        modifier = Modifier.padding(start = 0.5f.gridUnitsAsDp()),
                        contentDescription = "Next page",
                    )
                }
            }
        }
    }
}

