package com.fridge.manager.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalDrink
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SetMeal
import androidx.compose.material.icons.outlined.SoupKitchen
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TakeoutDining
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.ImageCompressor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.components.AiItemImportSection
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.components.StorageLocationManagementBottomSheet
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.components.resolveCategoryVisual
import com.fridge.manager.ui.components.resolveLocationIconVector
import com.fridge.manager.ui.components.toVisual
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FreshKitchenShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URL
import java.time.LocalDate
import kotlin.math.abs
import kotlin.reflect.KProperty

val LocalOkHttpClient = staticCompositionLocalOf<OkHttpClient?> { null }

private enum class ExpiryQuickFilter(val label: String) {
    ALL("보관 상태"),
    EXPIRING("임박 품목"),
    EXPIRED("만료 품목"),
}

private fun resolveLocationVector(loc: StorageLocationNode): ImageVector =
    resolveLocationIconVector(loc)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(
    households: List<HouseholdInfo>,
    currentHouseholdId: Long?,
    categories: List<HouseholdCategory>,
    locationsTree: List<StorageLocationNode>,
    flatLocations: List<StorageLocationNode>,
    items: List<FoodItem>,
    expiringOnlyInitial: Boolean,
    isRefreshing: Boolean = false,
    syncError: String? = null,
    onRefresh: () -> Unit = {},
    onSwitchHousehold: (Long) -> Unit,
    onUpdateHouseholdName: (String) -> Unit,
    onCreateLocation: (parentId: Long?, name: String, storageType: String, icon: String?) -> Unit,
    onUpdateLocation: (
        locationId: Long,
        parentId: Long?,
        changeParent: Boolean,
        name: String?,
        storageType: String?,
        icon: String?,
    ) -> Unit,
    onSwapLocationOrder: (StorageLocationNode, StorageLocationNode) -> Unit,
    onDeleteLocation: (locationId: Long, strategy: String, moveToLocationId: Long?) -> Unit,
    addItemDraft: AddItemDraftState,
    onCreateItem: (CreateItemRequest, CompressedItemPhotos?) -> Unit,
    onUpdateItem: (itemId: Long, request: UpdateItemRequest) -> Unit,
    onAdjustQuantity: (FoodItem, Double) -> Unit,
    onMoveItem: (itemId: Long, newLocationId: Long) -> Unit,
    onConsumeItem: (itemId: Long, amount: Double?, remainingQuantity: Double?, note: String?) -> Unit,
    onDiscardItem: (Long) -> Unit,
    onOpenProfile: () -> Unit = {},
) {
    val availableCategories = remember(categories) { effectiveCategories(categories) }
    var selectedLocationId by remember { mutableStateOf<Long?>(null) }
    var includeSubLocations by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var expiryFilter by remember(expiringOnlyInitial) {
        mutableStateOf(if (expiringOnlyInitial) ExpiryQuickFilter.EXPIRING else ExpiryQuickFilter.ALL)
    }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var sortByName by remember { mutableStateOf(false) }
    var showTreeManager by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    // Phase 27: 시트 열림 여부와 입력값은 ViewModel 초안에 둔다 (탭 이동·목록 갱신에도 유지)
    var showAddItemSheet by addItemDraft::isSheetOpen
    // 동기화 중 보관 장소 목록이 순간적으로 비어도 시트가 닫혔다 열리지 않도록 마지막 목록을 유지
    var lastNonEmptyLocations by remember { mutableStateOf(flatLocations) }
    if (flatLocations.isNotEmpty() && lastNonEmptyLocations !== flatLocations) {
        lastNonEmptyLocations = flatLocations
    }
    var showEditHouseholdNameDialog by remember { mutableStateOf(false) }
    var showHouseholdMenu by remember { mutableStateOf(false) }
    var moveTargetItem by remember { mutableStateOf<FoodItem?>(null) }
    var editTargetItem by remember { mutableStateOf<FoodItem?>(null) }
    var discardTargetItem by remember { mutableStateOf<FoodItem?>(null) }
    var detailTargetItemId by remember { mutableStateOf<Long?>(null) }
    val detailTargetItem = remember(items, detailTargetItemId) {
        detailTargetItemId?.let { id -> items.find { it.id == id } }
    }
    val currentHouseholdName = households.find { it.id == currentHouseholdId }?.name ?: "우리집 냉장고"
    val hasActiveFilters = selectedLocationId != null ||
        selectedCategory != null ||
        expiryFilter != ExpiryQuickFilter.ALL ||
        searchQuery.isNotBlank()

    val totalCount = items.size
    val urgentCount = items.count {
        it.expiryState == ExpiryState.EXPIRED ||
            it.expiryState == ExpiryState.TODAY ||
            it.expiryState == ExpiryState.EXPIRING_SOON
    }
    val rootLocations = remember(locationsTree, flatLocations) {
        if (locationsTree.isNotEmpty()) locationsTree else flatLocations.filter { it.parentId == null }
    }
    val locationNameMap = remember(flatLocations) {
        flatLocations.associate { it.id to it.name }
    }

    val allowedLocationIds = remember(selectedLocationId, includeSubLocations, flatLocations) {
        if (selectedLocationId == null) {
            null
        } else if (!includeSubLocations) {
            setOf(selectedLocationId!!)
        } else {
            collectDescendantIds(selectedLocationId!!, flatLocations)
        }
    }

    val filteredItems = remember(
        items,
        searchQuery,
        expiryFilter,
        selectedCategory,
        allowedLocationIds,
        sortByName,
    ) {
        items.filter { item ->
            val matchesQuery = searchQuery.isBlank() ||
                item.name.contains(searchQuery, ignoreCase = true) ||
                (item.memo?.contains(searchQuery, ignoreCase = true) == true)
            val matchesExpiry = when (expiryFilter) {
                ExpiryQuickFilter.ALL -> true
                ExpiryQuickFilter.EXPIRING -> item.expiryState in listOf(
                    ExpiryState.EXPIRED,
                    ExpiryState.TODAY,
                    ExpiryState.EXPIRING_SOON,
                )
                ExpiryQuickFilter.EXPIRED -> item.expiryState == ExpiryState.EXPIRED
            }
            val matchesCat = selectedCategory == null || item.category == selectedCategory
            val matchesLoc = allowedLocationIds == null || item.locationId in allowedLocationIds
            matchesQuery && matchesExpiry && matchesCat && matchesLoc
        }.let { list ->
            if (sortByName) {
                list.sortedBy { it.name }
            } else {
                list.sortedWith(compareBy({ it.dDay ?: Int.MAX_VALUE }, { it.name }))
            }
        }
    }

    Scaffold(
        containerColor = FreshKitchenColors.CanvasBackground,
        floatingActionButton = {
            if (flatLocations.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { showAddItemSheet = true },
                    containerColor = FreshKitchenColors.PrimaryTealDeep,
                    contentColor = Color.White,
                    shape = FreshKitchenShapes.Pill,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                        )
                    },
                    text = {
                        Text("품목 추가", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    },
                )
            }
        },
    ) { padding ->
        val pullToRefreshState = rememberPullToRefreshState()
        LaunchedEffect(isRefreshing) {
            if (!isRefreshing) {
                pullToRefreshState.snapTo(0f)
            }
        }
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            state = pullToRefreshState,
            indicator = {
                if (isRefreshing || pullToRefreshState.distanceFraction > 0.05f) {
                    PullToRefreshDefaults.Indicator(
                        state = pullToRefreshState,
                        isRefreshing = isRefreshing,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
                // 1. Ultra-Simple Single-Line Top Bar (Household Switcher + Search + Filter/Manage)
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (searchOpen) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 8.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = FreshKitchenColors.SurfaceWhite,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "식재료 이름 검색",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = FreshKitchenColors.TextMuted,
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = FreshKitchenColors.TextPrimary,
                                        ),
                                        cursorBrush = SolidColor(FreshKitchenColors.PrimaryTealDeep),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Text(
                                    text = "닫기",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier
                                        .clip(FreshKitchenShapes.Pill)
                                        .clickable {
                                            searchOpen = false
                                            searchQuery = ""
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    } else {
                        Box(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier
                                    .clip(FreshKitchenShapes.Control)
                                    .clickable { showHouseholdMenu = true }
                                    .padding(vertical = 4.dp, horizontal = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = currentHouseholdName,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = FreshKitchenColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "냉장고 전환 또는 이름 수정",
                                    tint = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showHouseholdMenu,
                                onDismissRequest = { showHouseholdMenu = false },
                            ) {
                                households.forEach { hh ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (hh.id == currentHouseholdId) "✓ ${hh.name}" else hh.name,
                                                fontWeight = if (hh.id == currentHouseholdId) FontWeight.Bold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            showHouseholdMenu = false
                                            if (hh.id != currentHouseholdId) {
                                                onSwitchHousehold(hh.id)
                                            }
                                        },
                                    )
                                }
                                HorizontalDivider(thickness = 0.5.dp, color = FreshKitchenColors.BorderSubtle)
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = null,
                                            tint = FreshKitchenColors.PrimaryTealDeep,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    text = { Text("냉장고 이름 수정") },
                                    onClick = {
                                        showHouseholdMenu = false
                                        showEditHouseholdNameDialog = true
                                    },
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            IconButton(
                                onClick = { searchOpen = true },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = "검색",
                                    tint = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            IconButton(
                                onClick = { showFilterSheet = true },
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selectedCategory != null || sortByName) {
                                            FreshKitchenColors.PrimarySoft
                                        } else {
                                            Color.Transparent
                                        },
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = "필터 및 장소 관리",
                                    tint = if (selectedCategory != null || sortByName) {
                                        FreshKitchenColors.PrimaryTealDeep
                                    } else {
                                        FreshKitchenColors.TextSecondary
                                    },
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 1.5. Sync Delay / Offline Error Banner (무한 로딩 대신 원인 표시 + 1탭 재시도)
            if (!syncError.isNullOrBlank()) {
                item(key = "sync-error-banner") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = FreshKitchenColors.TodayBg,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = FreshKitchenColors.TodayText,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = syncError,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = onRefresh,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "다시 시도",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.PrimaryTealDeep,
                                )
                            }
                        }
                    }
                }
            }

            // 2. Single-Row Zone Tabs (전체 · 냉장 · 냉동 · 실온...) + Urgent Chip
            item {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "zone-all") {
                        val selected = selectedLocationId == null
                        Surface(
                            onClick = { selectedLocationId = null },
                            shape = FreshKitchenShapes.Pill,
                            color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceWhite,
                        ) {
                            Text(
                                text = "전체 $totalCount",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                    items(rootLocations, key = { "zone-${it.id}" }) { loc ->
                        val selected = selectedLocationId == loc.id
                        Surface(
                            onClick = {
                                selectedLocationId = if (selected) null else loc.id
                            },
                            shape = FreshKitchenShapes.Pill,
                            color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceWhite,
                        ) {
                            Text(
                                text = loc.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (urgentCount > 0 || expiryFilter != ExpiryQuickFilter.ALL) {
                        item(key = "zone-urgent") {
                            val urgentSelected = expiryFilter != ExpiryQuickFilter.ALL
                            Surface(
                                onClick = {
                                    expiryFilter = if (urgentSelected) {
                                        ExpiryQuickFilter.ALL
                                    } else {
                                        ExpiryQuickFilter.EXPIRING
                                    }
                                },
                                shape = FreshKitchenShapes.Pill,
                                color = if (urgentSelected) FreshKitchenColors.ExpiredText else FreshKitchenColors.ExpiredBg,
                            ) {
                                Text(
                                    text = "임박 $urgentCount",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (urgentSelected) Color.White else FreshKitchenColors.ExpiredText,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 3. Main Grouped White List Card (Virtualized LazyColumn itemsIndexed)
            if (filteredItems.isEmpty()) {
                item(key = "inventory_empty") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        shape = FreshKitchenShapes.Card,
                        color = FreshKitchenColors.SurfaceWhite,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 44.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(FreshKitchenColors.SurfaceMuted),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Kitchen,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (hasActiveFilters) "조건에 맞는 식재료가 없어요" else "냉장고가 비어 있어요",
                                style = MaterialTheme.typography.titleMedium,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Text(
                                text = if (hasActiveFilters) {
                                    "필터를 초기화해 전체 목록을 확인해 보세요."
                                } else {
                                    "오른쪽 아래 버튼으로 식재료를 추가해 보세요."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                            if (hasActiveFilters) {
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = {
                                        selectedLocationId = null
                                        selectedCategory = null
                                        expiryFilter = ExpiryQuickFilter.ALL
                                        searchQuery = ""
                                        searchOpen = false
                                    },
                                    shape = FreshKitchenShapes.Control,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = FreshKitchenColors.PrimaryTealDeep,
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Text("필터 초기화", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = filteredItems,
                    key = { _, item -> item.id },
                ) { index, item ->
                    val isFirst = index == 0
                    val isLast = index == filteredItems.lastIndex
                    val cardShape = RoundedCornerShape(
                        topStart = if (isFirst) 20.dp else 0.dp,
                        topEnd = if (isFirst) 20.dp else 0.dp,
                        bottomStart = if (isLast) 20.dp else 0.dp,
                        bottomEnd = if (isLast) 20.dp else 0.dp,
                    )
                    val catMeta = remember(item.category, availableCategories) {
                        resolveCategoryVisual(item.category, availableCategories)
                    }
                    val badgeStyle = resolveExpiryBadgeStyle(item)
                    val locLabel = locationNameMap[item.locationId] ?: "보관 중"
                    val qtyText = "${formatQuantity(item.quantity)}${item.unit}"

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem()
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = if (isFirst) 10.dp else 0.dp,
                            ),
                        shape = cardShape,
                        color = FreshKitchenColors.SurfaceWhite,
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { detailTargetItemId = item.id }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                // Real Photo Thumbnail (fallback to clean monoline vector icon)
                                Surface(
                                    modifier = Modifier.size(48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    color = catMeta.softBg,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        if (!item.thumbImageUrl.isNullOrBlank()) {
                                            RemoteWebpImage(
                                                imageUrl = item.thumbImageUrl,
                                                contentDescription = item.name,
                                                modifier = Modifier.fillMaxSize(),
                                                fallback = {
                                                    Icon(
                                                        imageVector = catMeta.icon,
                                                        contentDescription = null,
                                                        tint = catMeta.accent,
                                                        modifier = Modifier.size(22.dp),
                                                    )
                                                },
                                            )
                                        } else {
                                            Icon(
                                                imageVector = catMeta.icon,
                                                contentDescription = null,
                                                tint = catMeta.accent,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                }

                                // Center 2-line hierarchy
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = FreshKitchenColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "$locLabel · $qtyText",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = FreshKitchenColors.TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                // Right D-Day Badge
                                Surface(
                                    shape = FreshKitchenShapes.Pill,
                                    color = badgeStyle.bgColor,
                                ) {
                                    Text(
                                        text = badgeStyle.text,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeStyle.textColor,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    )
                                }
                            }

                            if (!isLast) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 78.dp, end = 16.dp),
                                    thickness = 0.5.dp,
                                    color = FreshKitchenColors.CanvasBackground,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }

    if (showFilterSheet) {
        val filterSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = filterSheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = { com.fridge.manager.ui.components.FreshSheetDragHandle() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "필터 · 정렬 · 장소",
                        style = MaterialTheme.typography.titleMedium,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    if (hasActiveFilters || sortByName) {
                        TextButton(
                            onClick = {
                                selectedLocationId = null
                                selectedCategory = null
                                expiryFilter = ExpiryQuickFilter.ALL
                                sortByName = false
                            },
                        ) {
                            Text("초기화", color = FreshKitchenColors.PrimaryTealDeep)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("정렬 기준", style = MaterialTheme.typography.labelMedium, color = FreshKitchenColors.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(false to "유통기한 임박순", true to "이름순").forEach { (isName, label) ->
                            val selected = sortByName == isName
                            Surface(
                                onClick = { sortByName = isName },
                                shape = FreshKitchenShapes.Control,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("카테고리", style = MaterialTheme.typography.labelMedium, color = FreshKitchenColors.TextMuted)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            val selected = selectedCategory == null
                            Surface(
                                onClick = { selectedCategory = null },
                                shape = FreshKitchenShapes.Pill,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = "전체",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                        items(availableCategories, key = { it.code }) { cat ->
                            val selected = selectedCategory == cat.code
                            Surface(
                                onClick = { selectedCategory = if (selected) null else cat.code },
                                shape = FreshKitchenShapes.Pill,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = cat.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        showFilterSheet = false
                        showTreeManager = true
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.SurfaceMuted,
                        contentColor = FreshKitchenColors.TextPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("보관 장소 추가 · 편집하기", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showTreeManager) {
        StorageLocationManagementBottomSheet(
            flatLocations = flatLocations,
            activeItems = items,
            onDismiss = { showTreeManager = false },
            onCreateLocation = onCreateLocation,
            onUpdateLocation = onUpdateLocation,
            onSwapLocationOrder = onSwapLocationOrder,
            onDeleteLocation = onDeleteLocation,
        )
    }

    if (showEditHouseholdNameDialog) {
        var hhNameInput by remember(currentHouseholdName) { mutableStateOf(currentHouseholdName) }
        AlertDialog(
            onDismissRequest = { showEditHouseholdNameDialog = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("냉장고(가구) 이름 수정") },
            text = {
                OutlinedTextField(
                    value = hhNameInput,
                    onValueChange = { hhNameInput = it },
                    label = { Text("냉장고 이름") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateHouseholdName(hhNameInput.trim())
                        showEditHouseholdNameDialog = false
                    },
                    enabled = hhNameInput.trim().isNotEmpty(),
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(containerColor = FreshKitchenColors.PrimaryTealDeep),
                ) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showEditHouseholdNameDialog = false }) { Text("취소") }
            },
        )
    }

    if (discardTargetItem != null) {
        val target = discardTargetItem!!
        AlertDialog(
            onDismissRequest = { discardTargetItem = null },
            title = { Text("식재료를 폐기할까요?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    text = "'${target.name}' 품목을 폐기 처리하면 보관 목록에서 제거되고 변경 이력에 기록됩니다.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        discardTargetItem = null
                        if (detailTargetItemId == id) {
                            detailTargetItemId = null
                        }
                        onDiscardItem(id)
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.ExpiredText,
                        contentColor = Color.White,
                    ),
                ) { Text("폐기") }
            },
            dismissButton = {
                TextButton(onClick = { discardTargetItem = null }) {
                    Text("취소", color = FreshKitchenColors.TextSecondary)
                }
            },
        )
    }

    if (moveTargetItem != null && flatLocations.isNotEmpty()) {
        val target = moveTargetItem!!
        AlertDialog(
            onDismissRequest = { moveTargetItem = null },
            title = { Text("보관 장소 이동: ${target.name}", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    flatLocations.forEach { loc ->
                        val isCurrent = loc.id == target.locationId
                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = if (isCurrent) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isCurrent) {
                                    onMoveItem(target.id, loc.id)
                                    moveTargetItem = null
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(start = (12 + loc.depth * 12).dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = resolveLocationVector(loc),
                                    contentDescription = null,
                                    tint = if (isCurrent) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = loc.name + if (isCurrent) " (현재)" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moveTargetItem = null }) { Text("닫기") }
            },
        )
    }

    val addItemLocations = flatLocations.ifEmpty { lastNonEmptyLocations }
    if (showAddItemSheet && addItemLocations.isNotEmpty()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAddItemSheet = false },
            sheetState = sheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 4.dp)
                        .width(40.dp)
                        .height(4.dp)
                        .clip(FreshKitchenShapes.Pill)
                        .background(FreshKitchenColors.NeutralTrack),
                )
            },
        ) {
            AddItemSheetContent(
                draft = addItemDraft,
                flatLocations = addItemLocations,
                categories = availableCategories,
                initialLocationId = selectedLocationId ?: addItemLocations.first().id,
                onDismiss = { showAddItemSheet = false },
                // 시트는 등록 성공 시 ViewModel 이 닫는다 (실패 시 입력 유지)
                onSubmit = onCreateItem,
            )
        }
    }

    if (detailTargetItem != null) {
        val detailSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { detailTargetItemId = null },
            sheetState = detailSheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 4.dp)
                        .width(40.dp)
                        .height(4.dp)
                        .clip(FreshKitchenShapes.Pill)
                        .background(FreshKitchenColors.NeutralTrack),
                )
            },
        ) {
            FoodItemDetailSheetContent(
                item = detailTargetItem,
                categories = availableCategories,
                onDismiss = { detailTargetItemId = null },
                onEditClick = {
                    editTargetItem = detailTargetItem
                    detailTargetItemId = null
                },
                onAdjustQuantity = onAdjustQuantity,
                onMoveClick = { moveTargetItem = detailTargetItem },
                onRecordRemaining = { id, remainingQuantity, note ->
                    if (remainingQuantity <= 0.0) {
                        detailTargetItemId = null
                    }
                    onConsumeItem(id, null, remainingQuantity, note)
                },
                onConsumeItem = { id ->
                    detailTargetItemId = null
                    onConsumeItem(id, null, null, null)
                },
                onDiscardItem = { _ ->
                    discardTargetItem = detailTargetItem
                },
            )
        }
    }

    editTargetItem?.let { editing ->
        ItemEditBottomSheet(
            item = editing,
            categories = availableCategories,
            flatLocations = flatLocations,
            onDismiss = { editTargetItem = null },
            onSave = { req ->
                onUpdateItem(editing.id, req)
                editTargetItem = null
            },
        )
    }
}

@Composable
private fun SummaryStatCard(
    label: String,
    count: Int,
    icon: ImageVector,
    bgColor: Color,
    accentColor: Color,
    iconTint: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.PrimaryTealDeep else Color.Transparent,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "stat_border",
    )
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = FreshKitchenShapes.Card,
        color = bgColor,
        border = if (selected) BorderStroke(1.5.dp, borderColor) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextSecondary,
                    maxLines = 1,
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = accentColor)) {
                        append(count.toString())
                    }
                    withStyle(SpanStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = accentColor.copy(alpha = 0.75f))) {
                        append(" 개")
                    }
                },
            )
        }
    }
}

@Composable
private fun LocationPillChip(
    label: String,
    leadingIcon: ImageVector? = null,
    leadingIconTint: Color? = null,
    count: Int? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.SurfaceWhite,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.BorderSubtle,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_border",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) Color.White else FreshKitchenColors.TextPrimary,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_content",
    )
    Surface(
        onClick = onClick,
        shape = FreshKitchenShapes.Pill,
        color = containerColor,
        border = BorderStroke(width = 1.dp, color = borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) Color.White else (leadingIconTint ?: FreshKitchenColors.TextMuted),
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
            )
            if (count != null) {
                Surface(
                    shape = FreshKitchenShapes.Pill,
                    color = if (selected) Color.White.copy(alpha = 0.22f) else FreshKitchenColors.SurfaceMuted,
                ) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) Color.White else FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

private data class ExpiryBadgeStyle(
    val text: String,
    val bgColor: Color,
    val textColor: Color,
    val typeLabel: String,
)

private fun resolveExpiryBadgeStyle(item: FoodItem): ExpiryBadgeStyle {
    val expiryTypeLabel = when (item.expiryType) {
        "BEST_BEFORE" -> "유통기한"
        "USE_BY" -> "소비기한"
        else -> ""
    }
    return when (item.expiryState) {
        ExpiryState.EXPIRED -> ExpiryBadgeStyle(
            text = "D+${abs(item.dDay ?: 0)} 만료",
            bgColor = FreshKitchenColors.ExpiredBg,
            textColor = FreshKitchenColors.ExpiredText,
            typeLabel = expiryTypeLabel,
        )
        ExpiryState.TODAY -> ExpiryBadgeStyle(
            text = "D-Day",
            bgColor = FreshKitchenColors.TodayBg,
            textColor = FreshKitchenColors.TodayText,
            typeLabel = expiryTypeLabel,
        )
        ExpiryState.EXPIRING_SOON -> ExpiryBadgeStyle(
            text = "D-${item.dDay} $expiryTypeLabel".trim(),
            bgColor = FreshKitchenColors.ExpiringBg,
            textColor = FreshKitchenColors.ExpiringText,
            typeLabel = expiryTypeLabel,
        )
        ExpiryState.SAFE -> ExpiryBadgeStyle(
            text = "D-${item.dDay} $expiryTypeLabel".trim(),
            bgColor = FreshKitchenColors.SafeBg,
            textColor = FreshKitchenColors.SafeText,
            typeLabel = expiryTypeLabel,
        )
        ExpiryState.NONE -> ExpiryBadgeStyle(
            text = "기한 없음",
            bgColor = FreshKitchenColors.NoneBg,
            textColor = FreshKitchenColors.NoneText,
            typeLabel = expiryTypeLabel,
        )
    }
}

private fun formatQuantity(quantity: Double): String {
    return if (quantity % 1.0 == 0.0) {
        quantity.toInt().toString()
    } else {
        quantity.toString()
    }
}

@Composable
private fun FreshItemCard(
    item: FoodItem,
    categories: List<HouseholdCategory>,
    baselineQuantity: Double = item.quantity,
    onClick: () -> Unit,
    onAdjustQuantity: (FoodItem, Double) -> Unit,
    onMoveClick: () -> Unit,
    onConsumeItem: (Long) -> Unit,
    onDiscardItem: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val catMeta = remember(item.category, categories) {
        resolveCategoryVisual(item.category, categories)
    }
    val badgeStyle = resolveExpiryBadgeStyle(item)
    val dDayText = badgeStyle.text
    val badgeBg = badgeStyle.bgColor
    val badgeText = badgeStyle.textColor

    val qtyDisplay = formatQuantity(item.quantity)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(FreshKitchenShapes.Card)
            .clickable(onClick = onClick),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
        border = if (item.expiryState == ExpiryState.EXPIRED) {
            BorderStroke(1.dp, FreshKitchenColors.ExpiredText.copy(alpha = 0.25f))
        } else {
            null
        },
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = FreshKitchenShapes.Control,
                    color = catMeta.softBg,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (!item.thumbImageUrl.isNullOrBlank()) {
                            RemoteWebpImage(
                                imageUrl = item.thumbImageUrl,
                                contentDescription = item.name,
                                modifier = Modifier.fillMaxSize(),
                                fallback = {
                                    Icon(
                                        imageVector = catMeta.icon,
                                        contentDescription = catMeta.label,
                                        tint = catMeta.accent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                            )
                        } else {
                            Icon(
                                imageVector = catMeta.icon,
                                contentDescription = catMeta.label,
                                tint = catMeta.accent,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = badgeBg,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                if (item.expiryState == ExpiryState.EXPIRED) {
                                    Icon(
                                        imageVector = Icons.Outlined.WarningAmber,
                                        contentDescription = null,
                                        tint = badgeText,
                                        modifier = Modifier.size(12.dp),
                                    )
                                } else if (item.expiryState == ExpiryState.NONE) {
                                    Icon(
                                        imageVector = Icons.Outlined.AllInclusive,
                                        contentDescription = null,
                                        tint = badgeText,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                                Text(
                                    text = dDayText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = badgeText,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Place,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = item.locationPath,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!item.memo.isNullOrBlank()) {
                        Text(
                            text = item.memo,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Animated Remaining Quantity ProgressBar
            val safeBaseline = baselineQuantity.coerceAtLeast(item.quantity).coerceAtLeast(0.01)
            val remainingRatio = (item.quantity / safeBaseline).toFloat().coerceIn(0f, 1f)
            val animatedRatio by animateFloatAsState(
                targetValue = remainingRatio,
                animationSpec = tween(
                    durationMillis = FreshKitchenMotion.StandardMs,
                    easing = FreshKitchenMotion.EnterEasing,
                ),
                label = "remaining_ratio",
            )
            val remainingPercent = (remainingRatio * 100f).roundToInt()
            val remainingBarColor = when {
                remainingPercent <= 25 -> FreshKitchenColors.ExpiredText
                remainingPercent <= 50 -> FreshKitchenColors.ExpiringText
                else -> FreshKitchenColors.PrimaryTealDeep
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "남은 양",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Text(
                        text = "$qtyDisplay / ${formatQuantity(safeBaseline)} ${item.unit} · $remainingPercent%",
                        style = MaterialTheme.typography.labelSmall,
                        color = remainingBarColor,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(FreshKitchenShapes.Pill)
                        .background(FreshKitchenColors.SurfaceMuted),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedRatio)
                            .height(5.dp)
                            .clip(FreshKitchenShapes.Pill)
                            .background(remainingBarColor),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // Single-line Quick Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Compact Pill Stepper
                Row(
                    modifier = Modifier
                        .clip(FreshKitchenShapes.Control)
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAdjustQuantity(item, -1.0) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "−",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Text(
                        text = "$qtyDisplay ${item.unit}",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAdjustQuantity(item, 1.0) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "+",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                }

                // Compact Action Pills (Move / Discard / Consume)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionPillButton(
                        label = "이동",
                        icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                        bgColor = FreshKitchenColors.SurfaceMuted,
                        contentColor = FreshKitchenColors.TextPrimary,
                        onClick = onMoveClick,
                    )
                    val isExpired = item.expiryState == ExpiryState.EXPIRED
                    ActionPillButton(
                        label = "폐기",
                        icon = Icons.Outlined.DeleteOutline,
                        bgColor = if (isExpired) FreshKitchenColors.ExpiredText else FreshKitchenColors.ExpiredBg,
                        contentColor = if (isExpired) Color.White else FreshKitchenColors.ExpiredText,
                        onClick = { onDiscardItem(item.id) },
                    )
                    ActionPillButton(
                        label = "소비",
                        icon = Icons.Outlined.Check,
                        bgColor = FreshKitchenColors.PrimaryTealDeep,
                        contentColor = Color.White,
                        onClick = { onConsumeItem(item.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionPillButton(
    label: String,
    icon: ImageVector,
    bgColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** 초안 값을 읽고 쓰는 지역 위임 프로퍼티 (없는 값은 기본값으로 해석). */
private class DraftField<T>(private val get: () -> T, private val set: (T) -> Unit) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = get()
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = set(value)
}

private enum class PhotoScanMode(val label: String, val hint: String) {
    INGREDIENT("식재료 사진", "실물 식재료를 찍어 2단계 WebP(1280px/400px)로 저장합니다."),
    RECEIPT("영수증", "영수증을 촬영해 구매 내역 참고용 이미지로 함께 보관합니다."),
    BARCODE("바코드", "상품 바코드 라벨을 촬영해 품목 이미지로 첨부합니다."),
}

@Composable
private fun AddItemSheetContent(
    draft: AddItemDraftState,
    flatLocations: List<StorageLocationNode>,
    categories: List<HouseholdCategory>,
    initialLocationId: Long,
    onDismiss: () -> Unit,
    onSubmit: (CreateItemRequest, CompressedItemPhotos?) -> Unit,
) {
    val context = LocalContext.current
    val availableCategories = remember(categories) { effectiveCategories(categories) }
    // Phase 27: 입력값은 ViewModel 초안(draft)에 저장한다. 이 시트가 다시 구성되어도 유지된다.
    var name by draft::name
    var locationId by DraftField(
        get = { draft.resolveLocationId(flatLocations.map { it.id }, initialLocationId) },
        set = { draft.locationId = it },
    )
    var category by DraftField(
        get = { draft.resolveCategory(availableCategories.map { it.code }) },
        set = { draft.category = it },
    )
    var qty by draft::quantity
    var unit by draft::unit
    var expiryType by draft::expiryType
    var expiryDate by draft::expiryDate
    var memo by draft::memo
    var scanMode by DraftField(
        get = {
            PhotoScanMode.entries.firstOrNull { it.name == draft.scanModeName }
                ?: PhotoScanMode.INGREDIENT
        },
        set = { draft.scanModeName = it.name },
    )
    var compressedPhotos by draft::photos
    var photoError by remember { mutableStateOf<String?>(null) }
    var isCompressingPhoto by remember { mutableStateOf(false) }
    var pendingCameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val handlePickedUri: (Uri, String?) -> Unit = { uri, tempFilePath ->
        coroutineScope.launch {
            isCompressingPhoto = true
            photoError = null
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(ImageCompressor.compressFromUri(context, uri))
                } catch (err: Throwable) {
                    Result.failure(err)
                } finally {
                    if (!tempFilePath.isNullOrBlank()) {
                        runCatching { File(tempFilePath).delete() }
                    }
                }
            }
            isCompressingPhoto = false
            result.onSuccess { photos ->
                compressedPhotos = photos
                photoError = null
            }.onFailure { err ->
                photoError = err.message ?: "이미지를 처리할 수 없습니다."
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            handlePickedUri(uri, null)
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        val tempPath = pendingCameraFilePath
        pendingCameraUri = null
        pendingCameraFilePath = null
        if (success && uri != null) {
            handlePickedUri(uri, tempPath)
        } else if (!tempPath.isNullOrBlank()) {
            runCatching { File(tempPath).delete() }
        }
    }

    val selectedLoc = flatLocations.find { it.id == locationId } ?: flatLocations.first()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = FreshKitchenColors.PrimaryTealDeep,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = "새 품목 등록",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = FreshKitchenColors.TextPrimary,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (draft.hasContent && !draft.isSubmitting) {
                    TextButton(onClick = { draft.clearFields() }) {
                        Text(
                            text = "초기화",
                            style = MaterialTheme.typography.labelLarge,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(FreshKitchenColors.SurfaceMuted)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "닫기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Phase 28: AI 챗봇 사진 인식 결과(JSON) 붙여넣기
        AiItemImportSection(
            draft = draft,
            categories = availableCategories,
            locations = flatLocations,
        )

        // Photo Registration Section (Optional)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "사진으로 등록 (선택)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.PrimarySoft,
                    ) {
                        Text(
                            text = "WebP 자동 압축",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                // Scan Mode Chips
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PhotoScanMode.entries.forEach { mode ->
                        val selected = scanMode == mode
                        Surface(
                            onClick = { scanMode = mode },
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(
                                1.dp,
                                if (selected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.BorderSubtle,
                            ),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) Color.White else FreshKitchenColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                Text(
                    text = scanMode.hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )

                // Camera / Gallery Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        onClick = {
                            runCatching {
                                val photoDir = File(context.cacheDir, "camera_photos").apply { mkdirs() }
                                val photoFile = File.createTempFile("item_", ".jpg", photoDir)
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    photoFile,
                                )
                                uri to photoFile.absolutePath
                            }.onSuccess { (uri, path) ->
                                pendingCameraUri = uri
                                pendingCameraFilePath = path
                                cameraLauncher.launch(uri)
                            }.onFailure { err ->
                                photoError = err.message ?: "카메라를 실행할 수 없습니다."
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 11.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = FreshKitchenColors.PrimaryTealDeep,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "카메라 촬영",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        }
                    }

                    Surface(
                        onClick = { galleryLauncher.launch("image/*") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 11.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = null,
                                tint = FreshKitchenColors.PrimaryTealDeep,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "앨범에서 선택",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        }
                    }
                }

                if (isCompressingPhoto) {
                    Text(
                        text = "사진을 최적화(WebP 압축)하는 중...",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.PrimaryTealDeep,
                    )
                }

                // Preview Card
                val previewPhotos = compressedPhotos
                if (previewPhotos != null) {
                    val thumbBitmap = remember(previewPhotos) {
                        BitmapFactory.decodeByteArray(
                            previewPhotos.thumbBytes,
                            0,
                            previewPhotos.thumbBytes.size,
                        )?.asImageBitmap()
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.PrimaryTealDeep.copy(alpha = 0.25f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (thumbBitmap != null) {
                                Image(
                                    bitmap = thumbBitmap,
                                    contentDescription = "선택된 사진 미리보기",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = "${scanMode.label} 첨부 준비 완료",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.PrimaryTealDeep,
                                )
                                Text(
                                    text = "상세 ${(previewPhotos.detailBytes.size / 1024).coerceAtLeast(1)}KB · 썸네일 ${(previewPhotos.thumbBytes.size / 1024).coerceAtLeast(1)}KB (WebP)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                            }
                            IconButton(
                                onClick = { compressedPhotos = null },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "사진 제거",
                                    tint = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                } else if (photoError != null) {
                    Text(
                        text = photoError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.ExpiredText,
                    )
                }
            }
        }

        // Item Name
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "품목명 *",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(FreshKitchenColors.SurfaceMuted)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (name.isEmpty()) {
                        Text(
                            text = "예: 서울우유 1L, 대파 1단",
                            color = FreshKitchenColors.TextMuted,
                            fontSize = 15.sp,
                        )
                    }
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = FreshKitchenColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        cursorBrush = SolidColor(FreshKitchenColors.PrimaryTealDeep),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (name.isNotEmpty()) {
                    IconButton(onClick = { name = "" }, modifier = Modifier.size(26.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Cancel,
                            contentDescription = "지우기",
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Storage Location (Mint-tinted Card with Grid Chips)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "보관 장소 *",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = "장소 선택 가능",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = FreshKitchenColors.MintGlow,
                border = BorderStroke(1.dp, FreshKitchenColors.MintBorder),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Breadcrumb pill
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = resolveLocationVector(selectedLoc),
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.size(16.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = FreshKitchenColors.PrimarySoft,
                        ) {
                            Text(
                                text = selectedLoc.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.PrimaryDark,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Text(
                        text = "빠른 위치 변경",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )

                    // 2-column grid of locations
                    val rows = flatLocations.chunked(2)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        rows.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                pair.forEach { loc ->
                                    val isSel = loc.id == locationId
                                    Surface(
                                        onClick = { locationId = loc.id },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isSel) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.SurfaceWhite,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSel) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.BorderSubtle,
                                        ),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            if (isSel) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Text(
                                                text = loc.name,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (isSel) Color.White else FreshKitchenColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Category Chips
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "카테고리",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextPrimary,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                availableCategories.forEach { cat ->
                    val visual = cat.toVisual()
                    LocationPillChip(
                        label = visual.label,
                        leadingIcon = visual.icon,
                        leadingIconTint = visual.accent,
                        selected = category.equals(cat.code, ignoreCase = true),
                        onClick = { category = cat.code },
                    )
                }
            }
        }

        // Quantity & Unit
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "수량 및 단위",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Stitch stepper with teal + button
                Row(
                    modifier = Modifier
                        .weight(1.2f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(FreshKitchenColors.SurfaceWhite)
                            .clickable { if (qty > 1.0) qty -= 1.0 },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("−", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)) {
                                append(if (qty % 1.0 == 0.0) qty.toInt().toString() else qty.toString())
                            }
                            withStyle(SpanStyle(fontSize = 12.sp, color = FreshKitchenColors.TextMuted)) {
                                append(" 수량")
                            }
                        },
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(FreshKitchenColors.PrimaryTealDeep)
                            .clickable { qty += 1.0 },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White)
                    }
                }

                // Unit soft input
                Row(
                    modifier = Modifier
                        .weight(0.9f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "단위:",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Spacer(Modifier.width(6.dp))
                    BasicTextField(
                        value = unit,
                        onValueChange = { unit = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = FreshKitchenColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        cursorBrush = SolidColor(FreshKitchenColors.PrimaryTealDeep),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "자주 쓰는 단위:",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
                listOf("개", "단", "봉", "팩", "병", "g", "kg", "ml").forEach { preset ->
                    val isSel = unit == preset
                    Surface(
                        onClick = { unit = preset },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSel) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted,
                    ) {
                        Text(
                            text = preset,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSel) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        // Expiry Type Segmented Pill & Date
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.CanvasBackground,
            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.size(17.dp),
                        )
                        Text(
                            text = "기한 관리",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Text(
                        text = if (expiryType == "NONE") "기한 없음" else "D-7 기본 추천",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.PrimaryTealDeep,
                    )
                }

                // 3-tab Segmented Track
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("USE_BY" to "소비기한", "BEST_BEFORE" to "유통기한", "NONE" to "기한 없음").forEach { (code, label) ->
                        val isSel = expiryType == code
                        Surface(
                            onClick = { expiryType = code },
                            shape = RoundedCornerShape(9.dp),
                            color = if (isSel) FreshKitchenColors.SurfaceWhite else Color.Transparent,
                            shadowElevation = if (isSel) 1.dp else 0.dp,
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSel) FreshKitchenColors.TextPrimary else FreshKitchenColors.TextMuted,
                                )
                            }
                        }
                    }
                }

                if (expiryType != "NONE") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(FreshKitchenColors.SurfaceWhite)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = expiryDate,
                            onValueChange = { expiryDate = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = FreshKitchenColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            cursorBrush = SolidColor(FreshKitchenColors.PrimaryTealDeep),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(3L to "+3일", 7L to "+1주", 30L to "+1개월").forEach { (days, label) ->
                            Surface(
                                onClick = { expiryDate = LocalDate.now().plusDays(days).toString() },
                                shape = RoundedCornerShape(999.dp),
                                color = FreshKitchenColors.SurfaceWhite,
                                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = FreshKitchenColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Memo (optional)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(FreshKitchenColors.SurfaceMuted)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (memo.isEmpty()) {
                    Text(
                        text = "메모 (선택, 예: 소분 밀폐 포장)",
                        color = FreshKitchenColors.TextMuted,
                        fontSize = 14.sp,
                    )
                }
                BasicTextField(
                    value = memo,
                    onValueChange = { memo = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = FreshKitchenColors.TextPrimary,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(FreshKitchenColors.PrimaryTealDeep),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        draft.submitError?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Button(
            onClick = {
                if (name.isNotBlank() && !draft.isSubmitting) {
                    onSubmit(
                        CreateItemRequest(
                            locationId = locationId,
                            name = name.trim(),
                            category = category,
                            quantity = qty,
                            unit = unit.ifBlank { "개" },
                            expiryDate = if (expiryType == "NONE") null else expiryDate.trim().ifBlank { null },
                            expiryType = expiryType,
                            memo = memo.trim().ifBlank { null },
                        ),
                        compressedPhotos,
                    )
                }
            },
            enabled = name.isNotBlank() && !draft.isSubmitting && !isCompressingPhoto,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = FreshKitchenColors.PrimaryTealDeep,
                contentColor = Color.White,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (draft.isSubmitting) "등록 중..." else "등록하기",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = FreshKitchenColors.TextMuted,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "등록 시 가족 구성원에게 알림이 전송됩니다.",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun FoodItemDetailSheetContent(
    item: FoodItem,
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    onEditClick: () -> Unit,
    onAdjustQuantity: (FoodItem, Double) -> Unit,
    onMoveClick: () -> Unit,
    onRecordRemaining: (itemId: Long, remainingQuantity: Double, note: String?) -> Unit,
    onConsumeItem: (Long) -> Unit,
    onDiscardItem: (Long) -> Unit,
) {
    val catMeta = remember(item.category, categories) {
        resolveCategoryVisual(item.category, categories)
    }
    val badgeStyle = resolveExpiryBadgeStyle(item)
    val qtyDisplay = formatQuantity(item.quantity)

    val statusLabel = when (item.status) {
        "CONSUMED" -> "소비 완료"
        "DISCARDED" -> "폐기됨"
        else -> "보관 중"
    }

    val (urgencyHint, progressRatio, progressColor) = when (item.expiryState) {
        ExpiryState.EXPIRED -> Triple(
            "${abs(item.dDay ?: 0)}일 경과 (확인 필요)",
            1f,
            FreshKitchenColors.ExpiredText,
        )
        ExpiryState.TODAY -> Triple(
            "오늘 마감",
            0.95f,
            FreshKitchenColors.TodayText,
        )
        ExpiryState.EXPIRING_SOON -> Triple(
            "${item.dDay ?: 0}일 후 마감 예정",
            0.78f,
            FreshKitchenColors.ExpiringText,
        )
        ExpiryState.SAFE -> Triple(
            "${item.dDay ?: 0}일 남음 (여유)",
            0.32f,
            FreshKitchenColors.SafeText,
        )
        ExpiryState.NONE -> Triple(
            "기한 미설정",
            0f,
            FreshKitchenColors.NoneText,
        )
    }

    val expiryTypeTitle = when (item.expiryType) {
        "BEST_BEFORE" -> "유통기한 기준"
        "USE_BY" -> "소비기한 기준"
        else -> "기한 없음"
    }

    val locationSegments = remember(item.locationPath) {
        item.locationPath.split(">").map { it.trim() }.filter { it.isNotEmpty() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: Category Icon + Badges + Name + Edit & Close Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(52.dp),
                shape = FreshKitchenShapes.Card,
                color = catMeta.softBg,
                border = BorderStroke(1.dp, catMeta.accent.copy(alpha = 0.14f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = catMeta.icon,
                        contentDescription = catMeta.label,
                        tint = catMeta.accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = catMeta.softBg,
                    ) {
                        Text(
                            text = catMeta.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = catMeta.accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeStyle.bgColor,
                    ) {
                        Text(
                            text = badgeStyle.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeStyle.textColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = FreshKitchenColors.TextPrimary,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(
                    onClick = onEditClick,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(FreshKitchenColors.PrimarySoft),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "정보 수정",
                        tint = FreshKitchenColors.PrimaryTealDeep,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(FreshKitchenColors.SurfaceMuted),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "닫기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        val highResUrl = item.detailImageUrl ?: item.thumbImageUrl
        if (!highResUrl.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceMuted,
                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
            ) {
                RemoteWebpImage(
                    imageUrl = highResUrl,
                    contentDescription = item.name,
                    modifier = Modifier.fillMaxSize(),
                    fallback = {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = catMeta.icon,
                                contentDescription = catMeta.label,
                                tint = catMeta.accent,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    },
                )
            }
        }

        // 1. Current Quantity Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "현재 보유 수량",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Text(
                        text = "$qtyDisplay ${item.unit}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                    border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(FreshKitchenColors.SurfaceMuted)
                                .clickable { onAdjustQuantity(item, -1.0) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "−",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        }
                        Text(
                            text = qtyDisplay,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(FreshKitchenColors.PrimarySoft)
                                .clickable { onAdjustQuantity(item, 1.0) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "+",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.PrimaryTealDeep,
                            )
                        }
                    }
                }
            }
        }

        // 1.5 Inline Partial Consumption & Remaining Quantity Card
        if (item.status == "ACTIVE" && item.quantity > 0.0) {
            PartialConsumeInlineCard(
                item = item,
                onRecordRemaining = { remaining, note ->
                    onRecordRemaining(item.id, remaining, note)
                },
            )
        }

        // 2. Storage Location Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Place,
                            contentDescription = null,
                            tint = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "보관 장소",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.PrimaryTealDeep.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onMoveClick),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.DriveFileMove,
                                contentDescription = null,
                                tint = FreshKitchenColors.PrimaryTealDeep,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "장소 이동",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.PrimaryTealDeep,
                            )
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Text(
                        text = buildAnnotatedString {
                            if (locationSegments.isEmpty()) {
                                append(item.locationPath)
                            } else {
                                locationSegments.forEachIndexed { idx, segment ->
                                    val isLast = idx == locationSegments.lastIndex
                                    withStyle(
                                        SpanStyle(
                                            color = if (isLast) {
                                                FreshKitchenColors.PrimaryTealDeep
                                            } else {
                                                FreshKitchenColors.TextSecondary
                                            },
                                            fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                    ) {
                                        append(segment)
                                    }
                                    if (!isLast) {
                                        withStyle(SpanStyle(color = FreshKitchenColors.TextMuted)) {
                                            append("  ›  ")
                                        }
                                    }
                                }
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // 3. Expiry Info Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CalendarToday,
                            contentDescription = null,
                            tint = badgeStyle.textColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "기한 정보",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.PrimarySoft,
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.PrimaryTealDeep,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = expiryTypeTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextMuted,
                            )
                            Text(
                                text = urgencyHint,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = badgeStyle.textColor,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.expiryDate ?: "날짜 미지정",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Text(
                                text = badgeStyle.text,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextSecondary,
                            )
                        }

                        if (item.expiryState != ExpiryState.NONE) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(FreshKitchenColors.SurfaceMuted),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progressRatio)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(progressColor),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Memo Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = FreshKitchenColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "메모",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Text(
                        text = item.memo?.takeIf { it.isNotBlank() } ?: "등록된 메모가 없습니다.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.memo.isNullOrBlank()) {
                            FreshKitchenColors.TextMuted
                        } else {
                            FreshKitchenColors.TextPrimary
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // 5. Bottom Action Bar (Discard / Consume Complete)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { onDiscardItem(item.id) },
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.ExpiredBg,
                    contentColor = FreshKitchenColors.ExpiredText,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("폐기", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            Button(
                onClick = { onConsumeItem(item.id) },
                modifier = Modifier
                    .weight(1.3f)
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.PrimaryTealDeep,
                    contentColor = Color.White,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircleOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("소비 완료", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

private fun formatQuantityValue(value: Double): String {
    val rounded = (value * 100.0).roundToInt() / 100.0
    return if (rounded % 1.0 == 0.0) {
        rounded.toLong().toString()
    } else {
        rounded.toString().trimEnd('0').trimEnd('.')
    }
}

@Composable
private fun PartialConsumeInlineCard(
    item: FoodItem,
    onRecordRemaining: (remainingQuantity: Double, note: String?) -> Unit,
) {
    val totalQty = item.quantity.coerceAtLeast(0.0)
    val initialConsumed = ((totalQty * 0.5) * 100.0).roundToInt() / 100.0
    val initialRemaining = ((totalQty - initialConsumed) * 100.0).roundToInt() / 100.0

    var selectedPresetIndex by remember(item.id, item.quantity) { mutableStateOf<Int?>(1) }
    var consumedText by remember(item.id, item.quantity) { mutableStateOf(formatQuantityValue(initialConsumed)) }
    var remainingText by remember(item.id, item.quantity) { mutableStateOf(formatQuantityValue(initialRemaining)) }
    var noteText by remember(item.id) { mutableStateOf("") }

    val parsedRemaining = remainingText.toDoubleOrNull()?.coerceIn(0.0, totalQty)
    val parsedConsumed = consumedText.toDoubleOrNull()?.coerceIn(0.0, totalQty)
    val effectiveRemaining = parsedRemaining ?: (totalQty - (parsedConsumed ?: 0.0)).coerceAtLeast(0.0)
    val effectiveConsumed = (totalQty - effectiveRemaining).coerceAtLeast(0.0)
    val remainingRatio = if (totalQty > 0.0) (effectiveRemaining / totalQty).toFloat().coerceIn(0f, 1f) else 0f
    val remainingPercent = (remainingRatio * 100f).roundToInt()
    val isValid = parsedRemaining != null && effectiveConsumed > 0.0

    val presets = listOf(
        ("1/4 먹음" to "75% 남음") to 0.25,
        ("절반 먹음" to "50% 남음") to 0.50,
        ("3/4 먹음" to "25% 남음") to 0.75,
        ("전부 먹음" to "소비 완료") to 1.00,
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Timer,
                    contentDescription = null,
                    tint = FreshKitchenColors.PrimaryTealDeep,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "먹고 남긴 양 기록 (부분 소비)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            }

            // Quick Ratio Chips (2x2)
            presets.chunked(2).forEachIndexed { rowIdx, rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowItems.forEachIndexed { colIdx, (labels, consumeRatio) ->
                        val idx = rowIdx * 2 + colIdx
                        val (title, sub) = labels
                        val isSelected = selectedPresetIndex == idx
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedPresetIndex = idx
                                    val c = ((totalQty * consumeRatio) * 100.0).roundToInt() / 100.0
                                    val r = ((totalQty - c) * 100.0).roundToInt() / 100.0
                                    consumedText = formatQuantityValue(c)
                                    remainingText = formatQuantityValue(r.coerceAtLeast(0.0))
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) FreshKitchenColors.PrimaryTealDeep else FreshKitchenColors.BorderSubtle,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) Color.White else FreshKitchenColors.TextPrimary,
                                )
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) Color.White.copy(alpha = 0.85f) else FreshKitchenColors.TextMuted,
                                )
                            }
                        }
                    }
                }
            }

            // 2-column synced inputs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "먹은 양 (${item.unit})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = FreshKitchenColors.SurfaceMuted,
                    ) {
                        BasicTextField(
                            value = consumedText,
                            onValueChange = { raw ->
                                selectedPresetIndex = null
                                consumedText = raw
                                val num = raw.toDoubleOrNull()
                                if (num != null && num >= 0.0) {
                                    val rem = (totalQty - num).coerceIn(0.0, totalQty)
                                    remainingText = formatQuantityValue(rem)
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.TextPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "남은 양 (${item.unit})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.PrimaryTealDeep,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = FreshKitchenColors.SurfaceMuted,
                    ) {
                        BasicTextField(
                            value = remainingText,
                            onValueChange = { raw ->
                                selectedPresetIndex = null
                                remainingText = raw
                                val num = raw.toDoubleOrNull()
                                if (num != null && num >= 0.0) {
                                    val cons = (totalQty - num).coerceIn(0.0, totalQty)
                                    consumedText = formatQuantityValue(cons)
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.PrimaryTealDeep,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // Mint preview banner
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = FreshKitchenColors.PrimarySoft,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (effectiveRemaining <= 0.0) {
                            "전량 소비 완료 처리됩니다"
                        } else {
                            "기록 후 남은 양: ${formatQuantityValue(effectiveRemaining)} ${item.unit} ($remainingPercent% 남음)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.PrimaryTealDeep,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.7f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(remainingRatio)
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(FreshKitchenColors.PrimaryTealDeep),
                        )
                    }
                }
            }

            // Optional note + inline Record button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceMuted,
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
                        if (noteText.isEmpty()) {
                            Text(
                                text = "예: 반만 먹고 냉장 보관",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                        BasicTextField(
                            value = noteText,
                            onValueChange = { noteText = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = FreshKitchenColors.TextPrimary,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Button(
                    onClick = {
                        val note = noteText.trim().takeIf { it.isNotEmpty() }
                        onRecordRemaining(effectiveRemaining, note)
                        noteText = ""
                    },
                    enabled = isValid,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.PrimaryTealDeep,
                        contentColor = Color.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text("남은 양 기록", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

private object RemoteWebpImageCache {
    private const val MAX_CACHE_BYTES = 16 * 1024 * 1024 // 16MB
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(url: String): Bitmap? = cache.get(url)
    fun put(url: String, bitmap: Bitmap) {
        cache.put(url, bitmap)
    }
}

@Composable
private fun RemoteWebpImage(
    imageUrl: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit = {},
) {
    val okHttpClient = LocalOkHttpClient.current
    var loadedBitmap by remember(imageUrl) {
        mutableStateOf(RemoteWebpImageCache.get(imageUrl)?.asImageBitmap())
    }

    LaunchedEffect(imageUrl, okHttpClient) {
        if (loadedBitmap != null) return@LaunchedEffect
        val cached = RemoteWebpImageCache.get(imageUrl)
        if (cached != null) {
            loadedBitmap = cached.asImageBitmap()
            return@LaunchedEffect
        }
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                if (okHttpClient != null) {
                    val req = Request.Builder().url(imageUrl).get().build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        resp.body?.byteStream()?.use { stream ->
                            BitmapFactory.decodeStream(stream)
                        }
                    }
                } else {
                    URL(imageUrl).openStream().use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                }
            }.getOrNull()
        }
        if (fetched != null) {
            RemoteWebpImageCache.put(imageUrl, fetched)
            loadedBitmap = fetched.asImageBitmap()
        }
    }

    val bmp = loadedBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        fallback()
    }
}

private fun collectDescendantIds(
    rootId: Long,
    flatLocations: List<StorageLocationNode>,
): Set<Long> {
    val result = mutableSetOf(rootId)
    val childrenByParent = flatLocations.groupBy { it.parentId }
    val queue = ArrayDeque<Long>()
    queue.add(rootId)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        childrenByParent[current].orEmpty().forEach { child ->
            if (result.add(child.id)) {
                queue.add(child.id)
            }
        }
    }
    return result
}
