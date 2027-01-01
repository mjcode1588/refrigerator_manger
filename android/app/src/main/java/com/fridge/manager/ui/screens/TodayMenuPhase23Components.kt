package com.fridge.manager.ui.screens

import com.fridge.manager.ui.main.MenuStageLabel
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.ui.main.Phase121PlayerNavigation
import com.fridge.manager.ui.main.LargeFontRowLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import com.fridge.manager.ui.main.PlayerNavigationDecision
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

private val YoutubeRed = Color(0xFFFF0033)

// -------------------------------------------------------------------------
// 조건 카드: 선택 식재료 칩 프리뷰 + 냉장고 재료 전용 체크박스
// -------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectedIngredientsPreview(
    selectedItems: List<FoodItem>,
    enabled: Boolean,
    onOpenPicker: () -> Unit,
    onRemove: (Long) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (selectedItems.isEmpty()) "주재료" else "선택한 주재료 ${selectedItems.size}개",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = FreshKitchenColors.TextPrimary,
            )
            OutlinedButton(
                onClick = onOpenPicker,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                shape = FreshKitchenShapes.Pill,
                border = BorderStroke(
                    1.dp,
                    if (enabled) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
                ),
                modifier = Modifier.heightIn(min = 32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "식재료 선택",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                )
            }
        }

        if (selectedItems.isEmpty()) {
            Surface(shape = FreshKitchenShapes.Pill, color = FreshKitchenColors.SurfaceMuted) {
                Text(
                    text = "전체 재료 · 임박순 자동 선택",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selectedItems.forEach { item ->
                    Surface(shape = FreshKitchenShapes.Pill, color = FreshKitchenColors.PrimarySoft) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.Primary,
                            )
                            menuDDayLabel(item.dDay)?.let { label ->
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = menuDDayColors(item.dDay).second,
                                )
                            }
                            // Phase 94: 터치 영역 48dp(기본 크기)
                            IconButton(
                                onClick = { onRemove(item.id) },
                                enabled = enabled,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "${item.name} 선택 해제",
                                    tint = FreshKitchenColors.Primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FridgeOnlyCheckboxRow(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(FreshKitchenShapes.Control)
            // Phase 130: 행 전체가 체크 상자 역할(화면 낭독기가 한 번 멈추고 상태를 읽음), 안쪽 체크 상자는 눌림 없음
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = FreshKitchenColors.Primary),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "냉장고에 있는 재료로만 추천",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = FreshKitchenColors.TextPrimary,
            )
            Text(
                text = "추가 장보기 없이 보유 재료와 기본 양념만 사용해요",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
            )
        }
    }
}

// -------------------------------------------------------------------------
// IngredientPickerBottomSheet
// -------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IngredientPickerBottomSheet(
    activeItems: List<FoodItem>,
    categories: List<HouseholdCategory>,
    initialSelectedIds: List<Long>,
    onDismiss: () -> Unit,
    onApply: (List<Long>) -> Unit,
) {
    val pickerLargeFont = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var categoryCode by remember { mutableStateOf(TodayMenuLogic.ALL_CATEGORY) }
    var draft by remember(initialSelectedIds) {
        mutableStateOf(TodayMenuLogic.sanitizeSelectedItemIds(initialSelectedIds, activeItems))
    }
    val chips = remember(activeItems, categories) { TodayMenuLogic.pickerCategories(activeItems, categories) }
    val visibleItems = remember(activeItems, query, categoryCode) {
        TodayMenuLogic.filterPickerItems(activeItems, query, categoryCode)
    }
    val limitReached = draft.size >= TodayMenuLogic.MAX_SELECTED_ITEMS

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Sheet,
        dragHandle = { FreshSheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "내 냉장고 식재료 선택",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 222: 제목이 남는 폭을 가져가 큰 글씨에서도 초기화 버튼이 눌리지 않게 하고, 제목으로 읽힌다
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = FreshKitchenShapes.Pill,
                    color = if (draft.isEmpty()) FreshKitchenColors.SurfaceMuted else FreshKitchenColors.Primary,
                ) {
                    Text(
                        text = "${draft.size}개 선택",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (draft.isEmpty()) FreshKitchenColors.TextSecondary else FreshKitchenColors.SurfaceWhite,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                TextButton(onClick = { draft = emptyList() }, enabled = draft.isNotEmpty()) {
                    Text("초기화", style = MaterialTheme.typography.labelMedium)
                }
            }

            Text(
                text = "고른 재료를 주재료로 우선 활용해요. 선택하지 않으면 전체 재료를 임박순으로 사용해요.",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
            )

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("식재료 이름 검색") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = "검색어 지우기")
                        }
                    }
                },
                singleLine = true,
                shape = FreshKitchenShapes.Pill,
                // Phase 222: 안내 글자만 있는 검색란에 이름을 붙인다
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "식재료 검색" },
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = TodayMenuLogic.ALL_CATEGORY) {
                    PickerCategoryChip(
                        label = "전체 ${activeItems.size}",
                        selected = categoryCode == TodayMenuLogic.ALL_CATEGORY,
                        onClick = { categoryCode = TodayMenuLogic.ALL_CATEGORY },
                    )
                }
                items(chips, key = { it.code }) { chip ->
                    PickerCategoryChip(
                        label = "${chip.label} ${chip.count}",
                        selected = categoryCode.equals(chip.code, ignoreCase = true),
                        onClick = { categoryCode = chip.code },
                    )
                }
            }

            if (limitReached) {
                Text(
                    text = "최대 ${TodayMenuLogic.MAX_SELECTED_ITEMS}개까지 선택할 수 있어요.",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.ExpiringText,
                )
            }

            if (visibleItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (activeItems.isEmpty()) "냉장고에 보유 중인 식재료가 없어요." else "검색 결과가 없어요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            } else {
                LazyColumn(
                    // Phase 222: 큰 글씨에서도 아래 적용 버튼이 보이게 목록만 줄어들며 스크롤한다
                    // Phase 224: 평소 글씨에서는 예전 높이(380dp)를 넘지 않는다(창이 화면 가득 커지지 않게)
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(if (pickerLargeFont) Modifier else Modifier.heightIn(max = 380.dp)),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        val checked = item.id in draft
                        PickerItemRow(
                            item = item,
                            checked = checked,
                            enabled = checked || !limitReached,
                            onToggle = { draft = TodayMenuLogic.toggleSelection(draft, item.id) },
                        )
                    }
                }
            }

            Button(
                onClick = { onApply(draft) },
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = FreshKitchenColors.SurfaceWhite,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(
                    text = if (draft.isEmpty()) "전체 재료로 추천받기" else "${draft.size}개 식재료 적용하기",
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun PickerCategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FreshKitchenColors.TextPrimary,
            selectedLabelColor = FreshKitchenColors.SurfaceWhite,
            containerColor = FreshKitchenColors.SurfaceMuted,
            labelColor = FreshKitchenColors.TextSecondary,
        ),
        border = null,
    )
}

@Composable
private fun PickerItemRow(
    item: FoodItem,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        shape = FreshKitchenShapes.Control,
        color = if (checked) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceSubtle,
        border = BorderStroke(
            1.dp,
            if (checked) FreshKitchenColors.AccentBorder else FreshKitchenColors.BorderSubtle,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(FreshKitchenShapes.Control)
            // Phase 130: 행 전체가 체크 상자 역할, 안쪽 체크 상자는 눌림 없음
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            ),
    ) {
        Row(
            modifier = Modifier.padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    colors = CheckboxDefaults.colors(checkedColor = FreshKitchenColors.Primary),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 222: 큰 글씨에서 이름이 잘리지 않게 두 줄까지
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatPickerQuantity(item.quantity)}${item.unit} · ${item.locationPath}",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val (bg, fg) = menuDDayColors(item.dDay)
            Surface(shape = FreshKitchenShapes.Pill, color = bg) {
                Text(
                    text = menuDDayLabel(item.dDay) ?: "기한 없음",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = fg,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

// -------------------------------------------------------------------------
// MenuGeneratingProgressCard
// -------------------------------------------------------------------------

@Composable
internal fun MenuGeneratingProgressCard(
    stage: String?,
    startedAtMs: Long?,
    fridgeOnly: Boolean,
    selectedCount: Int,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedSeconds = startedAtMs?.let { (nowMs - it) / 1_000L } ?: 0L

    val transition = rememberInfiniteTransition(label = "menu_skeleton")
    val shimmerAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "menu_skeleton_alpha",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.AccentBorder),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 3.dp,
                    color = FreshKitchenColors.Primary,
                    trackColor = FreshKitchenColors.PrimarySoft,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI가 오늘의 메뉴를 추천하고 있어요",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 222: 추천 시작을 낭독기가 알려 준다(경과 시간은 제외)
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Text(
                        text = TodayMenuLogic.formatElapsed(elapsedSeconds),
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                    // Phase 269: 얼마나 기다리면 되는지 알려 준다
                    Text(
                        text = MenuStageLabel.USUAL_DURATION,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }

            Surface(shape = FreshKitchenShapes.Pill, color = FreshKitchenColors.PrimarySoft) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = FreshKitchenColors.Primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        // Phase 269: 서버 단계 글(모델 이름·내부 용어)을 그대로 보이지 않고 쉬운 말로 바꿔 보여 준다
                        text = MenuStageLabel.of(stage),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.Primary,
                        // Phase 222: 단계 안내는 두 줄까지 보이고 바뀔 때 읽힌다
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            val conditionText = buildList {
                add(if (selectedCount > 0) "선택 주재료 ${selectedCount}개" else "전체 재료 임박순")
                if (fridgeOnly) add("냉장고 재료 전용")
            }.joinToString(" · ")
            Text(
                text = conditionText,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextSecondary,
            )

            // Skeleton placeholders
            Column(
                modifier = Modifier.alpha(shimmerAlpha),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SkeletonBar(widthFraction = 0.6f, height = 16)
                SkeletonBar(widthFraction = 0.9f, height = 12)
                SkeletonBar(widthFraction = 0.75f, height = 12)
                // Phase 269: 화면을 크게 차지하던 16:9 빈 상자를 없앴다(작은 막대만 남긴다)
            }
        }
    }
}

@Composable
private fun SkeletonBar(widthFraction: Float, height: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth(widthFraction)
            .height(height.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(FreshKitchenColors.SurfaceMuted),
    )
}

// -------------------------------------------------------------------------
// NO_FRIDGE_ONLY_MENU_FOUND 폴백 가이드 / fallback_notice 배너
// -------------------------------------------------------------------------

@Composable
internal fun FridgeOnlyFallbackGuideCard(
    message: String?,
    actionsEnabled: Boolean,
    onReselectIngredients: () -> Unit,
    onSwitchToShoppingMode: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.ExpiringBg),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Outlined.Kitchen,
                    contentDescription = null,
                    tint = FreshKitchenColors.ExpiringText,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "선택한 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 222: 안내가 뜨면 낭독기가 읽는다
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (!message.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
                // Phase 130: 버튼은 기본 48dp 누름 영역, 아이콘만 작게
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "닫기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Surface(shape = FreshKitchenShapes.Control, color = FreshKitchenColors.SafeBg) {
                Text(
                    text = "이번 시도는 오늘의 추천 횟수에서 차감되지 않았어요.",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.SafeText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            // Phase 158: 큰 글씨(1.3배~)에서는 두 버튼을 위아래로 놓고, 글자는 한 줄로 자르지 않는다
            val stackedButtons = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
            val reselectButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                OutlinedButton(
                    onClick = onReselectIngredients,
                    enabled = actionsEnabled,
                    shape = FreshKitchenShapes.Control,
                    border = BorderStroke(1.dp, FreshKitchenColors.Primary),
                    modifier = buttonModifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("식재료 다시 선택", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                }
            }
            val shoppingButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                    onClick = onSwitchToShoppingMode,
                    enabled = actionsEnabled,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = FreshKitchenColors.SurfaceWhite,
                    ),
                    modifier = buttonModifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Outlined.ShoppingCart, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("장보기 포함 추천", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                }
            }
            if (stackedButtons) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    reselectButton(Modifier.fillMaxWidth())
                    shoppingButton(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    reselectButton(Modifier.weight(1f))
                    shoppingButton(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun FallbackNoticeBanner(notice: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.ExpiringBg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = FreshKitchenColors.ExpiringText,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = notice,
                // Phase 269: 대신 고른 메뉴 안내는 본문 크기로(작은 글씨라 지나치기 쉬웠다)
                style = MaterialTheme.typography.bodyMedium,
                color = FreshKitchenColors.TextPrimary,
                // Phase 222: 안내가 뜨면 낭독기가 읽는다
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

// -------------------------------------------------------------------------
// 유튜브 16:9 썸네일 프리뷰 카드 & 인앱 플레이어
// -------------------------------------------------------------------------

@Composable
internal fun YoutubePreviewCard(
    videoId: String,
    title: String?,
    onPlay: () -> Unit,
) {
    Surface(
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(FreshKitchenShapes.Control)
            // Phase 222: 버튼으로 읽히게 역할을 붙인다
            .clickable(role = Role.Button, onClick = onPlay),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF111111)),
                contentAlignment = Alignment.Center,
            ) {
                YoutubeThumbnailImage(
                    videoId = videoId,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                )
                Box(
                    modifier = Modifier
                        .size(width = 64.dp, height = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(YoutubeRed),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "영상 재생",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Surface(
                    shape = FreshKitchenShapes.Pill,
                    color = Color.Black.copy(alpha = 0.7f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                ) {
                    Text(
                        text = "바로 재생",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(YoutubeRed),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title?.takeIf { it.isNotBlank() } ?: "유튜브 레시피 영상",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Phase 143: 펼친 메뉴 카드 맨 아래 한 줄 영상 행(64dp 썸네일 + `유튜브 영상 보기`).
 * 누르면 기존 인앱 플레이어 창을 연다(Phase 121 플레이어 이동 규칙 그대로).
 */
@Composable
internal fun YoutubeCompactRow(
    videoId: String,
    title: String?,
    onPlay: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(FreshKitchenShapes.Control)
            .clickable(role = Role.Button, onClickLabel = "영상 재생", onClick = onPlay)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(FreshKitchenShapes.Control)
                .background(Color(0xFF111111)),
            contentAlignment = Alignment.Center,
        ) {
            YoutubeThumbnailImage(videoId = videoId, modifier = Modifier.fillMaxSize())
            Box(
                modifier = Modifier
                    .size(width = 28.dp, height = 20.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(YoutubeRed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "유튜브 영상 보기",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = YoutubeRed,
            )
            title?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun YoutubeExternalLinkButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        shape = FreshKitchenShapes.Pill,
        border = BorderStroke(1.dp, YoutubeRed),
    ) {
        Text(
            text = "유튜브 영상 보기",
            style = MaterialTheme.typography.labelSmall,
            color = YoutubeRed,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
            tint = YoutubeRed,
            modifier = Modifier.size(14.dp),
        )
    }
}

private object YoutubeThumbnailCache {
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(videoId: String): Bitmap? = cache.get(videoId)
    fun put(videoId: String, bitmap: Bitmap) {
        cache.put(videoId, bitmap)
    }
}

/**
 * 고정 호스트(`img.youtube.com`) 썸네일을 인증 헤더 없이 직접 로드합니다.
 * (앱 API용 `OkHttpClient`를 쓰지 않아 Bearer 토큰이 외부로 전송되지 않습니다.)
 */
@Composable
internal fun YoutubeThumbnailImage(videoId: String, modifier: Modifier = Modifier) {
    var bitmap by remember(videoId) { mutableStateOf(YoutubeThumbnailCache.get(videoId)) }
    LaunchedEffect(videoId) {
        if (bitmap != null || !TodayMenuLogic.isValidYoutubeVideoId(videoId)) return@LaunchedEffect
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(TodayMenuLogic.youtubeThumbnailUrl(videoId)).openConnection() as HttpURLConnection
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.instanceFollowRedirects = false
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                        null
                    } else {
                        conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }
        if (fetched != null) {
            YoutubeThumbnailCache.put(videoId, fetched)
            bitmap = fetched
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "유튜브 영상 썸네일",
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YoutubePlayerDialog(
    videoId: String,
    title: String?,
    onOpenInYoutubeApp: () -> Unit,
    onDismiss: () -> Unit,
    // Phase 121: 플레이어 안에서 누른 YouTube 밖 링크는 외부 브라우저로(안전한 열기 함수)
    onOpenExternalUrl: (String) -> Unit = {},
) {
    if (!TodayMenuLogic.isValidYoutubeVideoId(videoId)) return
    val currentOpenExternal by rememberUpdatedState(onOpenExternalUrl)
    val embedUrl = remember(videoId) { TodayMenuLogic.youtubeEmbedUrl(videoId) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(videoId) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            shape = FreshKitchenShapes.Card,
            color = Color(0xFF0F0F0F),
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title?.takeIf { it.isNotBlank() } ?: "유튜브 레시피 영상",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenInYoutubeApp) {
                        Text(
                            text = "유튜브 앱으로 열기",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "닫기", tint = Color.White)
                    }
                }
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.setSupportMultipleWindows(false)
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            setBackgroundColor(android.graphics.Color.BLACK)
                            webViewClient = YoutubeAllowlistWebViewClient { url -> currentOpenExternal(url) }
                            // YouTube 임베드 정책상 WebView에서는 앱 식별 Referer가 필요합니다.
                            loadUrl(embedUrl, mapOf("Referer" to "https://${ctx.packageName}"))
                            webViewRef = this
                        }
                    },
                )
                Text(
                    text = "영상이 재생되지 않으면 '유튜브 앱으로 열기'를 눌러주세요.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFAAAAAA),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/**
 * 인앱 유튜브 플레이어 WebView.
 * Phase 121: 페이지 이동은 YouTube 도메인만, 그 밖의 링크는 사용자가 누른 경우 외부 브라우저로(`Phase121PlayerNavigation`).
 * 하위 리소스 요청은 기존 넓은 허용 목록만.
 */
private class YoutubeAllowlistWebViewClient(
    private val onOpenExternal: (String) -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val decision = Phase121PlayerNavigation.decideNavigation(
            url = request?.url?.toString(),
            isMainFrame = request?.isForMainFrame ?: true,
            hasGesture = request?.hasGesture() ?: false,
        )
        return when (decision) {
            PlayerNavigationDecision.Allow -> false
            PlayerNavigationDecision.Block -> true
            is PlayerNavigationDecision.OpenExternal -> {
                onOpenExternal(decision.url)
                true
            }
        }
    }

    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url ?: return null
        if (!Phase121PlayerNavigation.allowSubresource(url.toString())) {
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        return null
    }
}

// -------------------------------------------------------------------------
// 공통 헬퍼
// -------------------------------------------------------------------------

internal fun menuDDayLabel(dDay: Int?): String? = when {
    dDay == null -> null
    dDay < 0 -> "D+${-dDay}"
    dDay == 0 -> "D-Day"
    else -> "D-$dDay"
}

internal fun menuDDayColors(dDay: Int?): Pair<Color, Color> = when {
    dDay == null -> FreshKitchenColors.NoneBg to FreshKitchenColors.NoneText
    dDay < 0 -> FreshKitchenColors.ExpiredBg to FreshKitchenColors.ExpiredText
    dDay == 0 -> FreshKitchenColors.TodayBg to FreshKitchenColors.TodayText
    dDay <= 3 -> FreshKitchenColors.ExpiringBg to FreshKitchenColors.ExpiringText
    else -> FreshKitchenColors.SafeBg to FreshKitchenColors.SafeText
}

private fun formatPickerQuantity(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()
