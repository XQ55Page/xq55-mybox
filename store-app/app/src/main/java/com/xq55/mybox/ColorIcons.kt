package com.xq55.mybox

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** XQ55 Color Icons (xq55-rules/color-icons): shown beside rows and titles when chosen in the menu. The colours never change. */
internal object IconHues {
    val green = Color(0xFF319451)
    val pink = Color(0xFFD4577C)
    val purple = Color(0xFF956CDD)
    val teal = Color(0xFF179193)
    val grey = Color(0xFF788490)
    val orange = Color(0xFFCC661B)
    /** Those the store's drawings use. */
    val all = listOf(green, pink, purple, teal, grey, orange)
}

/** What a row or a title shows: a drawing of the set, or for a language its [letter] in white on a spot. */
internal class RowIcon private constructor(@DrawableRes val picture: Int?, val letter: String) {
    companion object {
        fun picture(@DrawableRes picture: Int) = RowIcon(picture, "")
        fun letter(letter: String) = RowIcon(null, letter)
    }
}

/** [onColour]: what is behind is too strong or too grey for 3:1 with the icon, which gets a piece of the plain menu colour under it. */
@Composable
internal fun ColorIcon(icon: RowIcon, onColour: Boolean = false) = Box(Modifier.size(24.dp).clearAndSetSemantics { }, Alignment.Center) {
    if (onColour) Box(Modifier.requiredSize(34.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.small))
    if (icon.picture != null) Image(painterResource(icon.picture), null, Modifier.requiredSize(28.dp))
    else Box(Modifier.requiredSize(22.dp, 20.dp).background(IconHues.teal, RoundedCornerShape(3.dp)), Alignment.Center) {
        val size = with(LocalDensity.current) { 14.dp.toSp() } // a drawing: it does not grow with the text
        BasicText(icon.letter, style = TextStyle(Color.White, size, FontWeight.Bold), maxLines = 1, softWrap = false)
    }
}
