package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BakeryDining
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.LocalGroceryStore
import androidx.compose.material.icons.filled.LocalMall
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.SetMeal
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

data class StoreBrandVisual(
    val brandKey: String,
    val badgeText: String?,
    val backgroundColor: Color,
    val contentColor: Color,
    val accentColor: Color,
    val fallbackIcon: ImageVector? = null,
    val isCircular: Boolean = true
)

object StoreBrandCatalog {

    fun resolve(name: String, brand: String, shopType: String): StoreBrandVisual {
        val haystack = "$brand $name".lowercase(Locale.ROOT)
        return when {
            "esselunga" in haystack -> StoreBrandVisual(
                brandKey = "esselunga",
                badgeText = "E",
                backgroundColor = Color(0xFFC62828),
                contentColor = Color.White,
                accentColor = Color(0xFFFFCDD2)
            )
            "coop" in haystack -> StoreBrandVisual(
                brandKey = "coop",
                badgeText = "COOP",
                backgroundColor = Color(0xFFE53935),
                contentColor = Color.White,
                accentColor = Color(0xFFFFEBEE),
                isCircular = false
            )
            "conad" in haystack -> StoreBrandVisual(
                brandKey = "conad",
                badgeText = "CONAD",
                backgroundColor = Color(0xFFE65100),
                contentColor = Color.White,
                accentColor = Color(0xFFFFE0B2),
                isCircular = false
            )
            "carrefour" in haystack -> StoreBrandVisual(
                brandKey = "carrefour",
                badgeText = "C",
                backgroundColor = Color(0xFF1565C0),
                contentColor = Color.White,
                accentColor = Color(0xFFE53935)
            )
            "lidl" in haystack -> StoreBrandVisual(
                brandKey = "lidl",
                badgeText = "LIDL",
                backgroundColor = Color(0xFF0D47A1),
                contentColor = Color(0xFFFFEB3B),
                accentColor = Color(0xFFD32F2F)
            )
            "eurospin" in haystack -> StoreBrandVisual(
                brandKey = "eurospin",
                badgeText = "ES",
                backgroundColor = Color(0xFF1A237E),
                contentColor = Color(0xFFFFD54F),
                accentColor = Color(0xFFFFCA28)
            )
            "aldi" in haystack -> StoreBrandVisual(
                brandKey = "aldi",
                badgeText = "ALDI",
                backgroundColor = Color(0xFF003366),
                contentColor = Color(0xFF4FC3F7),
                accentColor = Color(0xFFFF8F00),
                isCircular = false
            )
            "pam" in haystack || "panorama" in haystack -> StoreBrandVisual(
                brandKey = "pam",
                badgeText = "PAM",
                backgroundColor = Color(0xFFB71C1C),
                contentColor = Color.White,
                accentColor = Color(0xFFFFCDD2)
            )
            Regex("\\bmd\\b").containsMatchIn(haystack) || "md discount" in haystack -> StoreBrandVisual(
                brandKey = "md",
                badgeText = "MD",
                backgroundColor = Color(0xFFFBC02D),
                contentColor = Color(0xFF1A237E),
                accentColor = Color(0xFF1A237E)
            )
            "penny" in haystack -> StoreBrandVisual(
                brandKey = "penny",
                badgeText = "PENNY",
                backgroundColor = Color(0xFFD32F2F),
                contentColor = Color(0xFFFFEB3B),
                accentColor = Color(0xFFFFEB3B),
                isCircular = false
            )
            "despar" in haystack || "eurospar" in haystack || "interspar" in haystack -> StoreBrandVisual(
                brandKey = "despar",
                badgeText = "SPAR",
                backgroundColor = Color(0xFF2E7D32),
                contentColor = Color.White,
                accentColor = Color(0xFFD32F2F)
            )
            "bennet" in haystack -> StoreBrandVisual(
                brandKey = "bennet",
                badgeText = "B",
                backgroundColor = Color(0xFFAD1457),
                contentColor = Color.White,
                accentColor = Color(0xFFF8BBD0)
            )
            "famila" in haystack -> StoreBrandVisual(
                brandKey = "famila",
                badgeText = "F",
                backgroundColor = Color(0xFFD84315),
                contentColor = Color(0xFFFFF59D),
                accentColor = Color(0xFFFFEB3B)
            )
            "unes" in haystack || Regex("\\bu2\\b").containsMatchIn(haystack) -> StoreBrandVisual(
                brandKey = "unes",
                badgeText = "U2",
                backgroundColor = Color(0xFF33691E),
                contentColor = Color.White,
                accentColor = Color(0xFFDCEDC8)
            )
            "iper" in haystack -> StoreBrandVisual(
                brandKey = "iper",
                badgeText = "IPER",
                backgroundColor = Color(0xFF00695C),
                contentColor = Color.White,
                accentColor = Color(0xFFB2DFDB),
                isCircular = false
            )
            "naturasi" in haystack || "natura sì" in haystack -> StoreBrandVisual(
                brandKey = "naturasi",
                badgeText = "NS",
                backgroundColor = Color(0xFF388E3C),
                contentColor = Color.White,
                accentColor = Color(0xFFC8E6C9)
            )
            "tigot" in haystack -> StoreBrandVisual(
                brandKey = "tigota",
                badgeText = "T",
                backgroundColor = Color(0xFFC2185B),
                contentColor = Color.White,
                accentColor = Color(0xFFFCE4EC)
            )
            "acqua & sapone" in haystack || "acqua e sapone" in haystack -> StoreBrandVisual(
                brandKey = "acquasapone",
                badgeText = "A&S",
                backgroundColor = Color(0xFF0277BD),
                contentColor = Color.White,
                accentColor = Color(0xFFB3E5FC)
            )
            "crai" in haystack -> StoreBrandVisual(
                brandKey = "crai",
                badgeText = "CRAI",
                backgroundColor = Color(0xFFC62828),
                contentColor = Color.White,
                accentColor = Color(0xFF4CAF50)
            )
            "sigma" in haystack -> StoreBrandVisual(
                brandKey = "sigma",
                badgeText = "Σ",
                backgroundColor = Color(0xFF1976D2),
                contentColor = Color.White,
                accentColor = Color(0xFFBBDEFB)
            )
            "todis" in haystack -> StoreBrandVisual(
                brandKey = "todis",
                badgeText = "TODIS",
                backgroundColor = Color(0xFFEF6C00),
                contentColor = Color.White,
                accentColor = Color(0xFFFFE0B2),
                isCircular = false
            )
            "il gigante" in haystack || "gigante" in haystack -> StoreBrandVisual(
                brandKey = "gigante",
                badgeText = "G",
                backgroundColor = Color(0xFF283593),
                contentColor = Color.White,
                accentColor = Color(0xFFFF5252)
            )
            "gulliver" in haystack -> StoreBrandVisual(
                brandKey = "gulliver",
                badgeText = "GUL",
                backgroundColor = Color(0xFF00838F),
                contentColor = Color.White,
                accentColor = Color(0xFFFFCA28),
                isCircular = false
            )
            "galassia" in haystack -> StoreBrandVisual(
                brandKey = "galassia",
                badgeText = "GAL",
                backgroundColor = Color(0xFF4527A0),
                contentColor = Color.White,
                accentColor = Color(0xFFFFD54F)
            )
            "oasi" in haystack || "tigre" in haystack -> StoreBrandVisual(
                brandKey = "oasi",
                badgeText = "OASI",
                backgroundColor = Color(0xFFD84315),
                contentColor = Color.White,
                accentColor = Color(0xFFFFE082),
                isCircular = false
            )
            "dpiù" in haystack || "dpiu" in haystack || "d-più" in haystack || "d più" in haystack -> StoreBrandVisual(
                brandKey = "dpiu",
                badgeText = "D+",
                backgroundColor = Color(0xFF2E7D32),
                contentColor = Color(0xFFFFEB3B),
                accentColor = Color(0xFFFFEB3B)
            )
            "in's" in haystack || "ins mercato" in haystack -> StoreBrandVisual(
                brandKey = "ins",
                badgeText = "IN'S",
                backgroundColor = Color(0xFFC62828),
                contentColor = Color.White,
                accentColor = Color(0xFFFFCDD2),
                isCircular = false
            )
            "ekom" in haystack -> StoreBrandVisual(
                brandKey = "ekom",
                badgeText = "EKOM",
                backgroundColor = Color(0xFFEF6C00),
                contentColor = Color.White,
                accentColor = Color(0xFFFFE0B2),
                isCircular = false
            )
            "basko" in haystack -> StoreBrandVisual(
                brandKey = "basko",
                badgeText = "BASKO",
                backgroundColor = Color(0xFF1B5E20),
                contentColor = Color.White,
                accentColor = Color(0xFFC8E6C9),
                isCircular = false
            )
            "risparmio casa" in haystack -> StoreBrandVisual(
                brandKey = "risparmiocasa",
                badgeText = "RC",
                backgroundColor = Color(0xFFD81B60),
                contentColor = Color.White,
                accentColor = Color(0xFFF8BBD0)
            )
            "decò" in haystack || "deco" in haystack -> StoreBrandVisual(
                brandKey = "deco",
                badgeText = "DECÒ",
                backgroundColor = Color(0xFF1565C0),
                contentColor = Color.White,
                accentColor = Color(0xFFBBDEFB),
                isCircular = false
            )
            else -> resolveByShopType(name, shopType)
        }
    }

    private fun resolveByShopType(name: String, shopType: String): StoreBrandVisual {
        val initials = name.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifBlank { null }

        return when (shopType.lowercase(Locale.ROOT)) {
            "bakery" -> StoreBrandVisual(
                brandKey = "bakery",
                badgeText = null,
                backgroundColor = Color(0xFF8D6E63),
                contentColor = Color.White,
                accentColor = Color(0xFFFFE0B2),
                fallbackIcon = Icons.Filled.BakeryDining
            )
            "greengrocer", "organic" -> StoreBrandVisual(
                brandKey = "greengrocer",
                badgeText = null,
                backgroundColor = Color(0xFF2E7D32),
                contentColor = Color.White,
                accentColor = Color(0xFFC8E6C9),
                fallbackIcon = Icons.Filled.Eco
            )
            "butcher", "deli" -> StoreBrandVisual(
                brandKey = "butcher",
                badgeText = null,
                backgroundColor = Color(0xFF880E4F),
                contentColor = Color.White,
                accentColor = Color(0xFFF8BBD0),
                fallbackIcon = Icons.Filled.Restaurant
            )
            "seafood" -> StoreBrandVisual(
                brandKey = "seafood",
                badgeText = null,
                backgroundColor = Color(0xFF0277BD),
                contentColor = Color.White,
                accentColor = Color(0xFFB3E5FC),
                fallbackIcon = Icons.Filled.SetMeal
            )
            "chemist" -> StoreBrandVisual(
                brandKey = "chemist",
                badgeText = null,
                backgroundColor = Color(0xFF00695C),
                contentColor = Color.White,
                accentColor = Color(0xFFB2DFDB),
                fallbackIcon = Icons.Filled.CleaningServices
            )
            "mall" -> StoreBrandVisual(
                brandKey = "mall",
                badgeText = "CC",
                backgroundColor = Color(0xFF3949AB),
                contentColor = Color.White,
                accentColor = Color(0xFFC5CAE9),
                fallbackIcon = Icons.Filled.LocalMall,
                isCircular = false
            )
            "supermarket", "hypermarket", "department_store", "wholesale", "discount" -> StoreBrandVisual(
                brandKey = "generic_supermarket",
                badgeText = initials,
                backgroundColor = Color(0xFF2E6B3E),
                contentColor = Color.White,
                accentColor = Color(0xFFA5D6A7),
                fallbackIcon = Icons.Filled.LocalGroceryStore
            )
            else -> StoreBrandVisual(
                brandKey = "generic_store",
                badgeText = initials,
                backgroundColor = Color(0xFF455A64),
                contentColor = Color.White,
                accentColor = Color(0xFFCFD8DC),
                fallbackIcon = Icons.Filled.Storefront
            )
        }
    }
}

@Composable
fun StoreBrandLogoBadge(
    name: String,
    brand: String,
    shopType: String,
    size: Dp = 36.dp,
    borderColor: Color = Color.White,
    modifier: Modifier = Modifier
) {
    val visual = StoreBrandCatalog.resolve(name, brand, shopType)
    val shape = if (visual.isCircular) CircleShape else RoundedCornerShape(size * 0.28f)

    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = visual.backgroundColor,
        border = BorderStroke(1.5.dp, borderColor),
        shadowElevation = 2.dp
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            // Brand geometric motif accent behind text for well-known chains
            if (visual.brandKey == "carrefour") {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val r = this.size.minDimension * 0.36f
                    val diamond = Path().apply {
                        moveTo(cx, cy - r)
                        lineTo(cx + r, cy)
                        lineTo(cx, cy + r)
                        lineTo(cx - r, cy)
                        close()
                    }
                    drawPath(diamond, color = visual.accentColor.copy(alpha = 0.85f))
                }
            } else if (visual.brandKey == "lidl") {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = visual.accentColor,
                        radius = this.size.minDimension * 0.38f,
                        center = Offset(this.size.width / 2f, this.size.height / 2f)
                    )
                }
            } else if (visual.brandKey == "conad") {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = visual.accentColor.copy(alpha = 0.22f),
                        radius = this.size.minDimension * 0.36f,
                        center = Offset(this.size.width * 0.72f, this.size.height * 0.28f)
                    )
                }
            }

            if (!visual.badgeText.isNullOrBlank()) {
                val fontSize = when {
                    visual.badgeText.length >= 5 -> (size.value * 0.22f).sp
                    visual.badgeText.length >= 4 -> (size.value * 0.25f).sp
                    visual.badgeText.length >= 2 -> (size.value * 0.32f).sp
                    else -> (size.value * 0.46f).sp
                }
                Text(
                    text = visual.badgeText,
                    color = visual.contentColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    lineHeight = fontSize
                )
            } else {
                Icon(
                    imageVector = visual.fallbackIcon ?: Icons.Filled.Storefront,
                    contentDescription = null,
                    tint = visual.contentColor,
                    modifier = Modifier.size(size * 0.56f)
                )
            }
        }
    }
}
