package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.model.AccountStatus
import com.example.data.model.QuotaStatus
import com.example.data.model.StorageAccountDoc
import com.example.ui.theme.BrandBlue
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusAmberSoft
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusEmeraldSoft
import com.example.ui.theme.StatusRed
import com.example.ui.theme.StatusRedSoft
import com.example.ui.theme.parseHexColor

@Composable
fun UnifiedLogo(
    size: Dp = 32.dp,
    showWordmark: Boolean = true,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            drawRoundRect(
                color = BrandBlue,
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = CornerRadius(w * 0.28f, h * 0.28f)
            )
            // Three overlapping cloud discs representing unified multi-drive pool
            drawCircle(
                color = Color(0xFFBFDBFE).copy(alpha = 0.85f),
                radius = w * 0.22f,
                center = Offset(w * 0.36f, h * 0.42f)
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.92f),
                radius = w * 0.24f,
                center = Offset(w * 0.56f, h * 0.46f)
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(w * 0.22f, h * 0.48f),
                size = Size(w * 0.56f, h * 0.26f),
                cornerRadius = CornerRadius(w * 0.14f, h * 0.14f)
            )
        }
        if (showWordmark) {
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = "Nine Lives",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Unified Drive Console",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun AccountAvatar(
    displayName: String,
    avatarUrl: String?,
    accentColorHex: String,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    val accent = parseHexColor(accentColorHex)
    val initials = displayName
        .split(" ", "@", ".", "-")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercase() }
        .ifEmpty { "G" }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = accent
        )
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = "$displayName avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
            )
        }
    }
}

@Composable
fun PoolAllocationBar(
    accounts: List<StorageAccountDoc>,
    totalVirtualCapacityBytes: Long,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(RoundedCornerShape(6.dp))
    ) {
        drawRect(color = trackColor, size = size)
        if (totalVirtualCapacityBytes <= 0L) return@Canvas
        var startX = 0f
        val verified = accounts.filter {
            it.accountStatus != AccountStatus.DISCONNECTED &&
                it.resolvedQuotaStatus == QuotaStatus.VERIFIED &&
                it.quotaLimitBytes > 0L
        }
        for (acct in verified) {
            val fraction = (acct.quotaUsageBytes.toDouble() / totalVirtualCapacityBytes.toDouble())
                .coerceIn(0.0, 1.0)
                .toFloat()
            val segWidth = (size.width * fraction).coerceAtLeast(0f)
            if (segWidth > 1f) {
                drawRect(
                    color = parseHexColor(acct.accountColor),
                    topLeft = Offset(startX, 0f),
                    size = Size((segWidth - 1.5f).coerceAtLeast(1f), size.height)
                )
                startX += segWidth
            }
        }
    }
}

@Composable
fun AccountStatusBadge(status: AccountStatus, modifier: Modifier = Modifier) {
    val (bg, fg) = when (status) {
        AccountStatus.READY -> StatusEmeraldSoft to StatusEmerald
        AccountStatus.NEEDS_REAUTH, AccountStatus.RATE_LIMITED -> StatusAmberSoft to StatusAmber
        AccountStatus.DISCONNECTED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        AccountStatus.ERROR -> StatusRedSoft to StatusRed
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(
            text = status.label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun QuotaStatusBadge(quotaStatus: QuotaStatus, modifier: Modifier = Modifier) {
    val (bg, fg) = when (quotaStatus) {
        QuotaStatus.VERIFIED -> StatusEmeraldSoft to StatusEmerald
        QuotaStatus.UNKNOWN -> StatusAmberSoft to StatusAmber
        QuotaStatus.UNAVAILABLE, QuotaStatus.FULL -> StatusRedSoft to StatusRed
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(
            text = quotaStatus.label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun InlineBanner(
    text: String,
    isError: Boolean = false,
    isWarning: Boolean = false,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val (bg, fg, icon) = when {
        isError -> Triple(StatusRedSoft, StatusRed, Icons.Outlined.ErrorOutline)
        isWarning -> Triple(StatusAmberSoft, StatusAmber, Icons.Outlined.WarningAmber)
        else -> Triple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, Icons.Outlined.Info)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, fg.copy(alpha = 0.25f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (onDismiss != null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = fg,
                modifier = Modifier.weight(1f)
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Dismiss message",
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    description: String,
    action: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(56.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(14.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (action != null) {
                Spacer(Modifier.height(6.dp))
                action()
            }
        }
    }
}
