// Layout measurements adapted from OASX 0.3.25 lib/config/app_metrics.dart & app_colors.dart.
package com.oas.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object OasDesignTokens {
    object Spacing { val xs = 4.dp; val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val sectionGap = 12.dp }
    object CornerRadius { val card = 12.dp; val button = 20.dp; val pill = 20.dp; val inner = 10.dp }

    /** OASX 0.3.25 AppRadius: dialog 14 / card 12 / input 10 / button 8 / menu 10 / tooltip 6. */
    object Radius {
        val dialog = 14.dp; val card = 12.dp; val input = 10.dp
        val button = 8.dp; val menu = 10.dp; val tooltip = 6.dp
    }

    /** OASX 0.3.25 AppSize: iconButton 28 / chip 26 / tab 28 / row 44 / field 34 / header 46. */
    object Size {
        val iconButton = 28.dp; val chip = 26.dp; val tab = 28.dp
        val row = 44.dp; val field = 34.dp; val header = 46.dp
        /** Account tab and mobile page tab share the 34dp height used by OASX widgets. */
        val accountTab = 34.dp
    }

    object Separator { val thickness = 1.dp; val inset = 12.dp }
    object Card { val elevation = 1.dp; val innerPadding = 12.dp }
    object StatusColors {
        val Running = Color(0xFF4CAF50)
        val RunningAccent = Color(0xFF43A047)
        val Pending = Color(0xFFFF9800)
        val AbnormalAccent = Color(0xFFF57C00)
        val Waiting = Color(0xFF607D8B)
        val Stopped = Color(0xFF9E9E9E)
    }
}

/** OASX accent teal: the selected account tab / page tab colour. Light #0E9E7A, dark #3CBFA0. */
@Composable
fun oasxTeal(): Color = if(LocalOasDark.current) Color(0xFF3CBFA0) else Color(0xFF0E9E7A)

/** Teal fill used behind the selected account tab / page tab. Light #DFF5EE, dark #16332C. */
@Composable
fun oasxTealDim(): Color = if(LocalOasDark.current) Color(0xFF16332C) else Color(0xFFDFF5EE)

/** `selectedBg`: the tinted row behind the currently selected task (light #EAF6F2 / dark #1F2E2A). */
@Composable
fun oasxSelectedBg(): Color = if(LocalOasDark.current) Color(0xFF1F2E2A) else Color(0xFFEAF6F2)

/** `selectedBorder`: hairline around a selected row (light #BEE8DC / dark #2C4A42). */
@Composable
fun oasxSelectedBorder(): Color = if(LocalOasDark.current) Color(0xFF2C4A42) else Color(0xFFBEE8DC)

/** `surface2`: filled icon buttons and date cells (light #EDEFF3 / dark #2F353E). */
@Composable
fun oasxSurface2(): Color = if(LocalOasDark.current) Color(0xFF2F353E) else Color(0xFFEDEFF3)

/** `surface3`: recessed tracks and hour cells (light #F0F2F5 / dark #232830). */
@Composable
fun oasxSurface3(): Color = if(LocalOasDark.current) Color(0xFF232830) else Color(0xFFF0F2F5)

/** `card`: panel-inner card fill (light #F7F8FA / dark #282D35). */
@Composable
fun oasxCard(): Color = if(LocalOasDark.current) Color(0xFF282D35) else Color(0xFFF7F8FA)

/** `panel`: the white surface every dashboard section sits on (light #FFFFFF / dark #20242A). */
@Composable
fun oasxPanel(): Color = if(LocalOasDark.current) Color(0xFF20242A) else Color(0xFFFFFFFF)

/** OASX `_Panel`: white card, 12dp corners, 1px hairline. Children own their own padding. */
@Composable
fun OasxPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.Surface(
        modifier = modifier,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(OasDesignTokens.Radius.card),
        color = oasxPanel(),
        border = androidx.compose.foundation.BorderStroke(1.dp, oasxBorder())
    ) { content() }
}

/** `border`: the 1px hairline OASX draws on every card (light #E1E5EB / dark #343B45). */
@Composable
fun oasxBorder(): Color = if(LocalOasDark.current) Color(0xFF343B45) else Color(0xFFE1E5EB)

/** `text2`: secondary body copy (light #5A6472 / dark #9BA5B2). */
@Composable
fun oasxText2(): Color = if(LocalOasDark.current) Color(0xFF9BA5B2) else Color(0xFF5A6472)

/** `text3`: labels, timestamps and hints (light #8B94A3 / dark #848D9A). */
@Composable
fun oasxText3(): Color = if(LocalOasDark.current) Color(0xFF848D9A) else Color(0xFF8B94A3)

/** Running / warning / updating / idle dots on account tabs, matching OASX ScriptState colours. */
@Composable
fun oasxStateGreen(): Color = if(LocalOasDark.current) Color(0xFF52B788) else Color(0xFF16A34A)

/** `red`: error bars and the stop button (light #DC2626 / dark #DB5A5E). */
@Composable
fun oasxRed(): Color = if(LocalOasDark.current) Color(0xFFDB5A5E) else Color(0xFFDC2626)

/** `blue`: the "wait" quick action (light #2563EB / dark #5C8BD9). */
@Composable
fun oasxBlue(): Color = if(LocalOasDark.current) Color(0xFF5C8BD9) else Color(0xFF2563EB)

@Composable
fun oasxStateYellow(): Color = if(LocalOasDark.current) Color(0xFFD9A441) else Color(0xFFD97706)
