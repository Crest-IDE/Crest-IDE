package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import com.crestide.icons.CrestIcons
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.ui.theme.LocalCrestColors

@Composable
fun CrestStatusBar(
    branchName: String = "main",
    lineCol: String = "Ln 1, Col 1",
    language: String = "JavaScript",
    encoding: String = "UTF-8"
) {
    val colors = LocalCrestColors.current
    val statusBarFg = if (colors.isDark) colors.textActive else androidx.compose.ui.graphics.Color.White

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .background(colors.accentPrimary)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left info
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = CrestIcons.SourceControl,
                contentDescription = null,
                tint = statusBarFg,
                modifier = Modifier.size(13.dp)
            )

            Spacer(modifier = Modifier.width(4.dp))

            Text(
                text = branchName,
                color = statusBarFg,
                fontSize = 11.sp
            )

            Spacer(modifier = Modifier.width(12.dp))

            Text(
                text = "0 ⊗ 0 ⚠️",
                color = statusBarFg,
                fontSize = 11.sp
            )
        }

        // Right info
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = lineCol,
                color = statusBarFg,
                fontSize = 11.sp
            )

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = encoding,
                color = statusBarFg,
                fontSize = 11.sp
            )

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = language,
                color = statusBarFg,
                fontSize = 11.sp
            )
        }
    }
}
