@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.parley.ui.common

import android.graphics.Matrix
import android.graphics.Path
import android.icu.text.BreakIterator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import app.parley.ui.theme.avatar

/** One of Material's shapes. Its outline is worked out once per size and shared by every row that uses it. */
private class PolygonShape(private val polygon: RoundedPolygon) : Shape {
    private val outlines = HashMap<Size, Outline>()

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = outlines.getOrPut(size) {
        if (outlines.size > MOST_SIZES) outlines.clear()
        val bounds = polygon.calculateBounds()
        val path = polygon.toPath(Path())
        path.transform(Matrix().apply {
            setTranslate(-bounds[0], -bounds[1])
            postScale(size.width / (bounds[2] - bounds[0]), size.height / (bounds[3] - bounds[1]))
        })
        Outline.Generic(path.asComposePath())
    }

    // An avatar in flight between two screens passes through many sizes; they are not worth keeping.
    private companion object { const val MOST_SIZES = 16 }
}

object HeroShapes {
    val cookie: Shape = PolygonShape(MaterialShapes.Cookie9Sided)
    val softCookie: Shape = PolygonShape(MaterialShapes.Cookie12Sided)
    val clover: Shape = PolygonShape(MaterialShapes.Clover4Leaf)
    val sunny: Shape = PolygonShape(MaterialShapes.Sunny)
}

/** Shapes with room for a letter in the middle, and with no meaning of their own: a heart would say something. */
private val PartyShapes: List<Shape> = listOf(
    MaterialShapes.Cookie4Sided, MaterialShapes.Cookie6Sided, MaterialShapes.Cookie7Sided, MaterialShapes.Cookie9Sided,
    MaterialShapes.Cookie12Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Clover8Leaf, MaterialShapes.Sunny,
    MaterialShapes.Pentagon, MaterialShapes.Gem, MaterialShapes.Square,
).map(::PolygonShape)

/** Which shape a person has, from who they are: the same on every screen and after every restart. */
fun shapeIndex(partyKey: String, shapes: Int): Int = partyKey.hashCode().mod(shapes)

fun partyShape(partyKey: String?): Shape = partyKey?.let { PartyShapes[shapeIndex(it, PartyShapes.size)] } ?: CircleShape

/** The first letter of a name; for a name without letters its first emoji; otherwise nothing. */
fun avatarText(name: String?): String? {
    val trimmed = name?.trim().orEmpty()
    trimmed.firstOrNull { it.isLetter() }?.let { return it.uppercase() }
    if (trimmed.isEmpty()) return null
    val first = BreakIterator.getCharacterInstance().run { setText(trimmed); trimmed.substring(first(), next()) }
    return first.takeIf { it.codePointAt(0) > 0x2000 }
}

/** Moss, because this is always the other party. Decorative: the name is always written next to it. */
@Composable
fun Avatar(name: String?, partyKey: String?, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val text = remember(name) { avatarText(name) }
    ShapeBox(partyShape(partyKey), size, MaterialTheme.colorScheme.avatar, modifier) {
        val color = MaterialTheme.colorScheme.onTertiaryContainer
        if (text != null) {
            // The shape does not grow with the font setting, so neither does its letter.
            val letter = with(LocalDensity.current) { (size * 0.42f).toSp() }
            Text(text, style = MaterialTheme.typography.titleMediumEmphasized.copy(fontSize = letter, lineHeight = letter), color = color)
        } else Icon(Icons.Outlined.Person, null, Modifier.size(size * 0.5f), tint = color)
    }
}

/** A large quiet shape with an icon: the one ornament a page gets. */
@Composable
fun HeroIcon(
    icon: ImageVector, shape: Shape, modifier: Modifier = Modifier, size: Dp = 104.dp,
    color: Color = MaterialTheme.colorScheme.primaryContainer, tint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) = ShapeBox(shape, size, color, modifier) { Icon(icon, null, Modifier.size(size * 0.42f), tint = tint) }

@Composable
private fun ShapeBox(shape: Shape, size: Dp, color: Color, modifier: Modifier, content: @Composable () -> Unit) =
    Box(modifier.size(size).clip(shape).background(color).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { content() }
