package com.millibar.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.I18n
import com.millibar.app.domain.i18n.LangCode
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.WeatherCondition
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

fun conditionIconAndTint(condition: WeatherCondition): Pair<ImageVector, Color> = when (condition) {
    WeatherCondition.CLEAR_DAY -> Icons.Rounded.WbSunny to AmberWarm
    WeatherCondition.CLEAR_NIGHT -> Icons.Rounded.NightsStay to Color(0xFF93C5FD)
    WeatherCondition.PARTLY_CLOUDY_DAY -> Icons.Rounded.WbCloudy to Color(0xFFFCD34D)
    WeatherCondition.PARTLY_CLOUDY_NIGHT -> Icons.Rounded.WbCloudy to Color(0xFF94A3B8)
    WeatherCondition.OVERCAST -> Icons.Rounded.Cloud to Color(0xFF94A3B8)
    WeatherCondition.FOG -> Icons.Rounded.Air to Color(0xFFCBD5E1)
    WeatherCondition.DRIZZLE -> Icons.Rounded.Grain to SkyAccent
    WeatherCondition.RAIN -> Icons.Rounded.WaterDrop to SkyAccent
    WeatherCondition.HEAVY_RAIN -> Icons.Rounded.WaterDrop to Color(0xFF3B82F6)
    WeatherCondition.SLEET -> Icons.Rounded.AcUnit to Color(0xFF7DD3FC)
    WeatherCondition.SNOW -> Icons.Rounded.AcUnit to Color(0xFFE0F2FE)
    WeatherCondition.THUNDERSTORM -> Icons.Rounded.Thunderstorm to AmberWarm
}

@Composable
fun ConditionIcon(
    condition: WeatherCondition,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val (icon, tint) = conditionIconAndTint(condition)
    Icon(
        imageVector = icon,
        contentDescription = condition.label,
        tint = tint,
        modifier = modifier.size(size),
    )
}

@Composable
fun ConfidencePill(
    confidenceScore: Int,
    agreeingModels: Int,
    totalModels: Int,
    modifier: Modifier = Modifier,
) {
    val (color, label) = when {
        confidenceScore >= 80 -> EmeraldOk to tr("High confidence", "Hohe Konfidenz", "Alta affidabilità")
        confidenceScore >= 60 -> AmberWarm to tr("Moderate spread", "Mittlere Streuung", "Dispersione moderata")
        else -> CoralWarn to tr("Low confidence", "Geringe Konfidenz", "Bassa affidabilità")
    }
    val modelsWord = tr("models", "Modelle", "modelli")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "$label · $agreeingModels/$totalModels $modelsWord",
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Volatile
private var formatterLocale: Locale = Locale.getDefault()

@Volatile
private var hourFormatter = DateTimeFormatter.ofPattern("HH:mm", formatterLocale)

@Volatile
private var dayShortFormatter = DateTimeFormatter.ofPattern("EEE d", formatterLocale)

@Volatile
private var dayHourFormatter = DateTimeFormatter.ofPattern("EEE HH:mm", formatterLocale)

// Memoized O(1) caches avoiding repeated ZoneId.systemDefault() JNI calls & DateTimeFormatter allocations during 90Hz LazyColumn flings
@Volatile
private var cachedZone: ZoneId = ZoneId.systemDefault()
private val hourCache = ConcurrentHashMap<Long, String>(512)
private val dayShortCache = ConcurrentHashMap<Long, String>(64)
private val dayHourCache = ConcurrentHashMap<Long, String>(256)
private val compassDirsEn = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
private val compassDirsDe = arrayOf("N", "NO", "O", "SO", "S", "SW", "W", "NW")
private val compassDirsIt = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")

fun setActiveAppLocale(langCode: LangCode) {
    val loc = langCode.javaLocale
    if (loc != formatterLocale) {
        formatterLocale = loc
        hourFormatter = DateTimeFormatter.ofPattern("HH:mm", loc)
        dayShortFormatter = DateTimeFormatter.ofPattern("EEE d", loc)
        dayHourFormatter = DateTimeFormatter.ofPattern("EEE HH:mm", loc)
        hourCache.clear()
        dayShortCache.clear()
        dayHourCache.clear()
    }
}

fun setActiveForecastZone(timezoneId: String?) {
    if (timezoneId.isNullOrBlank()) return
    val resolved = runCatching { ZoneId.of(timezoneId) }.getOrNull() ?: return
    if (resolved != cachedZone) {
        cachedZone = resolved
        hourCache.clear()
        dayShortCache.clear()
        dayHourCache.clear()
    }
}

fun formatLocalHour(epochSec: Long): String {
    hourCache[epochSec]?.let { return it }
    if (hourCache.size > 1024) hourCache.clear()
    val formatted = hourFormatter.format(Instant.ofEpochSecond(epochSec).atZone(cachedZone))
    hourCache[epochSec] = formatted
    return formatted
}

fun formatLocalDayShort(epochSec: Long): String {
    dayShortCache[epochSec]?.let { return it }
    if (dayShortCache.size > 128) dayShortCache.clear()
    val formatted = dayShortFormatter.format(Instant.ofEpochSecond(epochSec).atZone(cachedZone))
    dayShortCache[epochSec] = formatted
    return formatted
}

fun formatLocalDayHour(epochSec: Long): String {
    dayHourCache[epochSec]?.let { return it }
    if (dayHourCache.size > 512) dayHourCache.clear()
    val formatted = dayHourFormatter.format(Instant.ofEpochSecond(epochSec).atZone(cachedZone))
    dayHourCache[epochSec] = formatted
    return formatted
}

fun compassLabel(deg: Double?): String {
    if (deg == null) return "—"
    val idx = (((deg + 22.5) % 360.0) / 45.0).toInt().coerceIn(0, 7)
    val dirs = when (I18n.activeLang) {
        LangCode.DE -> compassDirsDe
        LangCode.IT -> compassDirsIt
        LangCode.EN -> compassDirsEn
    }
    return dirs[idx]
}
