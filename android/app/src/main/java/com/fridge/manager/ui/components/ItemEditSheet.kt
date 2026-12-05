package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemEditBottomSheet(
    item: FoodItem,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode>,
    onDismiss: () -> Unit,
    onSave: (UpdateItemRequest) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val availableCategories = remember(categories) { effectiveCategories(categories) }

    var name by remember(item) { mutableStateOf(item.name) }
    var categoryCode by remember(item) { mutableStateOf(item.category) }
    var locationId by remember(item) { mutableStateOf(item.locationId) }
    var quantityText by remember(item) {
        mutableStateOf(
            if (item.quantity % 1.0 == 0.0) item.quantity.toLong().toString()
            else item.quantity.toString(),
        )
    }
    var unit by remember(item) { mutableStateOf(item.unit) }
    var expiryType by remember(item) { mutableStateOf(item.expiryType) }
    var expiryDateText by remember(item) { mutableStateOf(item.expiryDate.orEmpty()) }
    var memo by remember(item) { mutableStateOf(item.memo.orEmpty()) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = FreshKitchenColors.SurfaceMuted,
        unfocusedContainerColor = FreshKitchenColors.SurfaceMuted,
        focusedBorderColor = FreshKitchenColors.PrimaryTealDeep,
        unfocusedBorderColor = Color.Transparent,
    )

    val parsedQty = quantityText.toDoubleOrNull()?.takeIf { it > 0.0 }
    val validDate = expiryDateText.isBlank() || runCatching { LocalDate.parse(expiryDateText.trim()) }.isSuccess
    val canSave = name.trim().isNotEmpty() && parsedQty != null && validDate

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "품목 정보 수정",
                style = MaterialTheme.typography.titleLarge,
                color = FreshKitchenColors.TextPrimary,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("품목명") },
                singleLine = true,
                shape = FreshKitchenShapes.Control,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = { quantityText = it },
                    label = { Text("수량") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = { unit = it },
                    label = { Text("단위") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = "카테고리",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                availableCategories.forEach { cat ->
                    val visual = cat.toVisual()
                    val selected = categoryCode.equals(cat.code, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = { categoryCode = cat.code },
                        label = { Text(cat.name) },
                        leadingIcon = {
                            Icon(
                                imageVector = visual.icon,
                                contentDescription = null,
                                tint = visual.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = visual.softBg,
                            selectedLabelColor = visual.accent,
                        ),
                    )
                }
            }

            Text(
                text = "보관 장소",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                flatLocations.forEach { loc ->
                    FilterChip(
                        selected = locationId == loc.id,
                        onClick = { locationId = loc.id },
                        label = {
                            Text(
                                text = loc.fullPath.ifBlank { loc.name },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
                        ),
                    )
                }
            }

            Text(
                text = "기한 유형",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "USE_BY" to "소비기한",
                    "BEST_BEFORE" to "유통기한",
                    "NONE" to "기한 없음",
                ).forEach { (code, label) ->
                    FilterChip(
                        selected = expiryType == code,
                        onClick = {
                            expiryType = code
                            if (code == "NONE") expiryDateText = ""
                        },
                        label = { Text(label) },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
                        ),
                    )
                }
            }

            if (expiryType != "NONE") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = expiryDateText,
                        onValueChange = { expiryDateText = it },
                        label = { Text("기한 날짜 (YYYY-MM-DD)") },
                        placeholder = { Text("예: 2026-12-31") },
                        isError = !validDate,
                        singleLine = true,
                        shape = FreshKitchenShapes.Control,
                        colors = fieldColors,
                        modifier = Modifier.weight(1f),
                    )
                    if (expiryDateText.isNotBlank()) {
                        TextButton(onClick = { expiryDateText = "" }) {
                            Text("지우기")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(3 to "+3일", 7 to "+7일", 14 to "+14일", 30 to "+30일").forEach { (days, label) ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                expiryDateText = LocalDate.now().plusDays(days.toLong()).toString()
                            },
                            label = { Text(label) },
                            shape = FreshKitchenShapes.Pill,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = memo,
                onValueChange = { memo = it },
                label = { Text("메모 (선택)") },
                singleLine = false,
                maxLines = 3,
                shape = FreshKitchenShapes.Control,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    val qty = parsedQty ?: return@Button
                    val normalizedDate = if (expiryType == "NONE") {
                        null
                    } else {
                        expiryDateText.trim().takeIf { it.isNotEmpty() }
                    }
                    val normalizedMemo = memo.trim().takeIf { it.isNotEmpty() }
                    onSave(
                        UpdateItemRequest(
                            locationId = locationId,
                            name = name.trim(),
                            category = categoryCode,
                            quantity = qty,
                            unit = unit.trim().ifEmpty { "개" },
                            expiryDate = normalizedDate,
                            clearExpiryDate = normalizedDate == null,
                            expiryType = expiryType,
                            memo = normalizedMemo,
                            clearMemo = normalizedMemo == null,
                        ),
                    )
                },
                enabled = canSave,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.PrimaryTealDeep,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text("수정 내용 저장")
            }
        }
    }
}
