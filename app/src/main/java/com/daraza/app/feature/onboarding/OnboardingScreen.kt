package com.daraza.app.feature.onboarding

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.daraza.app.R
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch

/** Test tags for the first-run flow; kept stable so instrumentation can walk the pages. */
object OnboardingTestTags {
    const val Root = "onboarding"
    const val Skip = "onboarding_skip"
    const val Back = "onboarding_back"
    const val Next = "onboarding_next"
}

private sealed interface Visual {
    data object Logo : Visual
    data class Glyph(@DrawableRes val res: Int) : Visual
}

private data class OnboardingPageData(
    val visual: Visual,
    @StringRes val title: Int,
    @StringRes val body: Int,
)

private val Pages = listOf(
    OnboardingPageData(
        visual = Visual.Logo,
        title = R.string.onboarding_welcome_title,
        body = R.string.onboarding_welcome_body,
    ),
    OnboardingPageData(
        visual = Visual.Glyph(R.drawable.ic_wallet_card),
        title = R.string.onboarding_track_title,
        body = R.string.onboarding_track_body,
    ),
    OnboardingPageData(
        visual = Visual.Glyph(R.drawable.ic_shield_lock),
        title = R.string.onboarding_private_title,
        body = R.string.onboarding_private_body,
    ),
)

/**
 * First-run introduction: three short pages, swipable or driven by Skip / Back / Continue.
 * [onFinished] is called from Skip and from the last page; the caller persists the flag once.
 * Shown instead of the app shell, so the bottom bar and snackbar host stay out of the way.
 */
@Composable
fun OnboardingRoute(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages = remember { Pages }
    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val isLastPage = currentPage == pages.lastIndex

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .padding(horizontal = Spacing.lg)
            .testTag(OnboardingTestTags.Root),
    ) {
        // Skip is only useful before the final page, where "Get started" already finishes.
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (isLastPage) {
                // Keep the pages the same height: "Get started" replaces Skip here.
                Spacer(modifier = Modifier.size(Size.minTouchTarget))
            } else {
                TextButton(
                    onClick = onFinished,
                    modifier = Modifier
                        .defaultMinSize(minHeight = Size.minTouchTarget)
                        .testTag(OnboardingTestTags.Skip),
                ) {
                    Text(stringResource(R.string.onboarding_skip))
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) { page ->
            OnboardingPage(pages[page])
        }

        PageIndicator(pageCount = pages.size, currentPage = currentPage)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.sm, bottom = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (currentPage > 0) {
                TextButton(
                    onClick = { scope.launch { pagerState.animateScrollToPage(currentPage - 1) } },
                    modifier = Modifier
                        .defaultMinSize(minHeight = Size.minTouchTarget)
                        .testTag(OnboardingTestTags.Back),
                ) {
                    Text(stringResource(R.string.action_back))
                }
            } else {
                // Keep the primary button in the same place on the first page.
                Spacer(modifier = Modifier.width(Size.minTouchTarget))
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = {
                    if (isLastPage) {
                        onFinished()
                    } else {
                        scope.launch { pagerState.animateScrollToPage(currentPage + 1) }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = Size.minTouchTarget)
                    .testTag(OnboardingTestTags.Next),
            ) {
                Text(
                    stringResource(
                        if (isLastPage) R.string.onboarding_get_started else R.string.action_continue,
                    ),
                )
            }
        }
    }
}

@Composable
private fun OnboardingPage(page: OnboardingPageData) {
    val extended = DarazaTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.sm, vertical = Spacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier
                .size(176.dp)
                .clip(CircleShape)
                .background(extended.mintTile),
            contentAlignment = Alignment.Center,
        ) {
            when (val visual = page.visual) {
                Visual.Logo -> Image(
                    painter = painterResource(R.drawable.daraza_logo),
                    contentDescription = null,
                    modifier = Modifier.size(112.dp),
                )
                is Visual.Glyph -> Icon(
                    painter = painterResource(visual.res),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(88.dp),
                )
            }
        }
        Text(
            text = stringResource(page.title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(page.body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PageIndicator(pageCount: Int, currentPage: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.sm),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(pageCount) { index ->
            val selected = index == currentPage
            val description = stringResource(R.string.onboarding_page_of, index + 1, pageCount)
            Box(
                modifier = Modifier
                    .padding(horizontal = Spacing.xxs)
                    .size(width = if (selected) 24.dp else 8.dp, height = 8.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                    )
                    .clearAndSetSemantics { contentDescription = description },
            )
        }
    }
}
