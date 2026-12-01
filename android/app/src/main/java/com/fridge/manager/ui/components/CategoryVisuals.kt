package com.fridge.manager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.BakeryDining
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Egg
import androidx.compose.material.icons.outlined.Fastfood
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Icecream
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LunchDining
import androidx.compose.material.icons.outlined.RamenDining
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.SetMeal
import androidx.compose.material.icons.outlined.SoupKitchen
import androidx.compose.material.icons.outlined.TakeoutDining
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

@Composable
fun FreshSheetDragHandle() {
    Box(
        modifier = Modifier
            .padding(top = 12.dp, bottom = 6.dp)
            .width(40.dp)
            .height(4.dp)
            .clip(FreshKitchenShapes.Pill)
            .background(FreshKitchenColors.NeutralTrack),
    )
}

data class CategoryVisual(
    val code: String,
    val label: String,
    val icon: ImageVector,
    val accent: Color,
    val softBg: Color,
)

data class IconChoice(
    val key: String,
    val label: String,
    val icon: ImageVector,
)

data class ColorChoice(
    val hex: String,
    val label: String,
    val color: Color,
)

data class StorageTypeChoice(
    val code: String,
    val label: String,
    val icon: ImageVector,
)

val DEFAULT_HOUSEHOLD_CATEGORIES: List<HouseholdCategory> = listOf(
    HouseholdCategory(-1L, 0L, "FRESH", "신선식품", "eco", "#00685F", 0, true),
    HouseholdCategory(-2L, 0L, "MEAT_FISH", "육류/수산", "set_meal", "#DC2626", 1, true),
    HouseholdCategory(-3L, 0L, "DAIRY", "유제품", "egg", "#2563EB", 2, true),
    HouseholdCategory(-4L, 0L, "PROCESSED", "가공/완제품", "inventory_2", "#D97706", 3, true),
    HouseholdCategory(-5L, 0L, "BEVERAGE", "음료", "local_cafe", "#0891B2", 4, true),
    HouseholdCategory(-6L, 0L, "SAUCE", "양념/소스", "soup_kitchen", "#7C3AED", 5, true),
    HouseholdCategory(-7L, 0L, "ETC", "기타", "category", "#64748B", 6, true),
)

val CATEGORY_ICON_CHOICES: List<IconChoice> = listOf(
    IconChoice("eco", "신선", Icons.Outlined.Eco),
    IconChoice("set_meal", "육류/수산", Icons.Outlined.SetMeal),
    IconChoice("egg", "유제품", Icons.Outlined.Egg),
    IconChoice("inventory_2", "가공품", Icons.Outlined.Inventory2),
    IconChoice("local_cafe", "음료", Icons.Outlined.LocalCafe),
    IconChoice("soup_kitchen", "양념", Icons.Outlined.SoupKitchen),
    IconChoice("takeout_dining", "밀키트", Icons.Outlined.TakeoutDining),
    IconChoice("ramen_dining", "면/반찬", Icons.Outlined.RamenDining),
    IconChoice("bakery_dining", "빵/간식", Icons.Outlined.BakeryDining),
    IconChoice("icecream", "디저트", Icons.Outlined.Icecream),
    IconChoice("lunch_dining", "간편식", Icons.Outlined.LunchDining),
    IconChoice("restaurant", "요리", Icons.Outlined.Restaurant),
    IconChoice("fastfood", "스낵", Icons.Outlined.Fastfood),
    IconChoice("label", "태그", Icons.AutoMirrored.Outlined.Label),
    IconChoice("category", "기타", Icons.Outlined.Category),
)

val CATEGORY_COLOR_CHOICES: List<ColorChoice> = listOf(
    ColorChoice("#00685F", "틸", Color(0xFF00685F)),
    ColorChoice("#15803D", "그린", Color(0xFF15803D)),
    ColorChoice("#DC2626", "레드", Color(0xFFDC2626)),
    ColorChoice("#EA580C", "오렌지", Color(0xFFEA580C)),
    ColorChoice("#D97706", "앰버", Color(0xFFD97706)),
    ColorChoice("#2563EB", "블루", Color(0xFF2563EB)),
    ColorChoice("#0891B2", "시안", Color(0xFF0891B2)),
    ColorChoice("#7C3AED", "퍼플", Color(0xFF7C3AED)),
    ColorChoice("#DB2777", "핑크", Color(0xFFDB2777)),
    ColorChoice("#64748B", "슬레이트", Color(0xFF64748B)),
)

val STORAGE_TYPE_CHOICES: List<StorageTypeChoice> = listOf(
    StorageTypeChoice("FRIDGE", "냉장", Icons.Outlined.Kitchen),
    StorageTypeChoice("FREEZER", "냉동", Icons.Outlined.AcUnit),
    StorageTypeChoice("PANTRY", "팬트리", Icons.Outlined.Inventory2),
    StorageTypeChoice("ROOM_TEMP", "실온", Icons.Outlined.Home),
    StorageTypeChoice("CUSTOM", "기타", Icons.Outlined.Folder),
)

val LOCATION_ICON_CHOICES: List<IconChoice> = listOf(
    IconChoice("kitchen", "냉장고", Icons.Outlined.Kitchen),
    IconChoice("ac_unit", "냉동실", Icons.Outlined.AcUnit),
    IconChoice("inventory_2", "팬트리", Icons.Outlined.Inventory2),
    IconChoice("eco", "채소칸", Icons.Outlined.Eco),
    IconChoice("home", "실온", Icons.Outlined.Home),
    IconChoice("folder", "구역", Icons.Outlined.Folder),
)

fun effectiveCategories(categories: List<HouseholdCategory>): List<HouseholdCategory> {
    return if (categories.isEmpty()) DEFAULT_HOUSEHOLD_CATEGORIES else categories
}

fun resolveCategoryIcon(iconKey: String?): ImageVector {
    return CATEGORY_ICON_CHOICES.find { it.key.equals(iconKey, ignoreCase = true) }?.icon
        ?: Icons.Outlined.Category
}

fun parseHexColor(colorHex: String?, fallback: Color = Color(0xFF00685F)): Color {
    if (colorHex.isNullOrBlank()) return fallback
    val clean = colorHex.trim().removePrefix("#")
    if (clean.length != 6) return fallback
    return runCatching {
        Color(android.graphics.Color.parseColor("#$clean"))
    }.getOrDefault(fallback)
}

fun HouseholdCategory.toVisual(): CategoryVisual {
    val accent = parseHexColor(colorHex, Color(0xFF64748B))
    return CategoryVisual(
        code = code,
        label = name,
        icon = resolveCategoryIcon(icon),
        accent = accent,
        softBg = accent.copy(alpha = 0.12f),
    )
}

fun resolveCategoryVisual(
    code: String,
    categories: List<HouseholdCategory>,
): CategoryVisual {
    val list = effectiveCategories(categories)
    val matched = list.find { it.code.equals(code, ignoreCase = true) }
        ?: DEFAULT_HOUSEHOLD_CATEGORIES.find { it.code.equals(code, ignoreCase = true) }
    return matched?.toVisual() ?: CategoryVisual(
        code = code,
        label = code,
        icon = Icons.Outlined.Category,
        accent = Color(0xFF64748B),
        softBg = Color(0xFFF1F5F9),
    )
}

fun storageTypeLabel(storageType: String): String {
    return STORAGE_TYPE_CHOICES.find { it.code.equals(storageType, ignoreCase = true) }?.label
        ?: "기타"
}

fun resolveLocationIconVector(loc: StorageLocationNode): ImageVector {
    val byIcon = LOCATION_ICON_CHOICES.find { it.key.equals(loc.icon, ignoreCase = true) }?.icon
    if (byIcon != null) return byIcon
    return when {
        loc.storageType.equals("FREEZER", ignoreCase = true) -> Icons.Outlined.AcUnit
        loc.storageType.equals("FRIDGE", ignoreCase = true) -> Icons.Outlined.Kitchen
        loc.storageType.equals("PANTRY", ignoreCase = true) -> Icons.Outlined.Inventory2
        loc.storageType.equals("ROOM_TEMP", ignoreCase = true) -> Icons.Outlined.Home
        else -> Icons.Outlined.Folder
    }
}
