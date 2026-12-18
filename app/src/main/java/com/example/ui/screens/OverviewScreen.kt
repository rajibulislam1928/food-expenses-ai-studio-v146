package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AddShoppingCart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fastfood
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.MemberContributionSummary
import com.example.domain.MemberStanding
import com.example.domain.MessCalculator
import com.example.domain.ReminderMessageBuilder
import com.example.ui.MessDashboardData
import com.example.ui.MessTab
import com.example.ui.theme.LiquidGlassSurfaceCard
import com.example.ui.theme.NegativeCrimson
import com.example.ui.theme.NegativeCrimsonDark
import com.example.ui.theme.PositiveEmerald
import com.example.ui.theme.PositiveEmeraldDark
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.isLiquidGlassDarkTheme

@Composable
fun OverviewScreen(
  data: MessDashboardData,
  isWideLayout: Boolean,
  onNavigateTab: (MessTab) -> Unit,
  onQuickAddBazaar: () -> Unit,
  onQuickBulkBazaar: () -> Unit,
  onQuickAddDeposit: () -> Unit,
  onShareInvite: () -> Unit,
  onDownloadReport: () -> Unit,
  onSendReminder: (MemberStanding) -> Unit,
) {
  val currency = data.activeGroup.currencySymbol
  val summary = data.summary
  val isDark = isLiquidGlassDarkTheme()
  val positiveColor = if (isDark) PositiveEmeraldDark else PositiveEmerald
  val negativeColor = if (isDark) NegativeCrimsonDark else NegativeCrimson
  var memberSearchQuery by remember { mutableStateOf("") }
  val filteredStandings =
    remember(summary.standings, memberSearchQuery) {
      MessCalculator.filterStandings(summary.standings, memberSearchQuery)
    }
  val contributionMap =
    remember(summary.standings, data.cycleTransactions) {
      summary.standings.associate { standing ->
        standing.member.id to
          MessCalculator.computeMemberContributions(standing.member.id, data.cycleTransactions)
      }
    }

  LazyColumn(
    modifier = Modifier.fillMaxSize().testTag("overview_list"),
    contentPadding = PaddingValues(14.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // 1. Hero Live Meal Rate Card (Emerald Green + Metallic Charcoal)
    item {
      LiquidGlassSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        emphasized = true,
        elevation = 2.dp,
      ) {
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .background(
                Brush.linearGradient(
                  colors =
                    if (isDark) {
                      listOf(Color(0xFF0E3E2E), Color(0xFF172024))
                    } else {
                      listOf(Color(0xFF0B6E4F), Color(0xFF184E43))
                    }
                )
              )
              .padding(18.dp)
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                  text = "LIVE MEAL RATE",
                  style = MaterialTheme.typography.labelMedium,
                  color = Color(0xFFC9F7E2),
                )
                Text(
                  text = "${MessCalculator.formatAmount(summary.mealRate, currency)} / meal",
                  style =
                    MaterialTheme.typography.displaySmall.merge(TabularNumberStyle).copy(
                      fontWeight = FontWeight.Bold
                    ),
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Spacer(modifier = Modifier.width(8.dp))
              Surface(
                color = Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
              ) {
                Text(
                  text = data.activeCycle?.label ?: "Active Cycle",
                  style = MaterialTheme.typography.labelLarge,
                  color = Color.White,
                  maxLines = 1,
                  softWrap = false,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              HeroStatPill(
                label = "Total Meals",
                value = MessCalculator.formatMeals(summary.totalMeals),
                modifier = Modifier.weight(1f),
              )
              HeroStatPill(
                label = "Bazaar Cost",
                value = MessCalculator.formatAmount(summary.totalBazaar, currency),
                modifier = Modifier.weight(1f),
              )
              HeroStatPill(
                label = "Pool Cash",
                value = MessCalculator.formatAmount(summary.messPoolCashBalance, currency),
                modifier = Modifier.weight(1f),
              )
            }
            if (summary.totalGuestMeals > 0.0) {
              Text(
                text =
                  "Own ${MessCalculator.formatMeals(summary.totalOwnMeals)} · Guest ${MessCalculator.formatMeals(summary.totalGuestMeals)}",
                style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                color = Color(0xFFC9F7E2),
              )
            }
          }
        }
      }
    }

    // 2. Quick Actions Strip
    item {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
          QuickActionChip(
            icon = Icons.Filled.Fastfood,
            label = "Log Meals",
            tag = "quick_log_meals",
            onClick = { onNavigateTab(MessTab.MEALS) },
          )
        }
        item {
          QuickActionChip(
            icon = Icons.Filled.AddShoppingCart,
            label = "Add Bazaar",
            tag = "quick_add_bazaar",
            onClick = onQuickAddBazaar,
          )
        }
        item {
          QuickActionChip(
            icon = Icons.Filled.PlaylistAddCheck,
            label = stringResource(R.string.bulk_bazaar),
            tag = "quick_bulk_bazaar",
            onClick = onQuickBulkBazaar,
          )
        }
        item {
          QuickActionChip(
            icon = Icons.Filled.Payments,
            label = "Add Deposit",
            tag = "quick_add_deposit",
            onClick = onQuickAddDeposit,
          )
        }
        item {
          QuickActionChip(
            icon = Icons.Filled.Share,
            label = "Invite (${data.activeGroup.inviteCode})",
            tag = "quick_share_invite",
            onClick = onShareInvite,
          )
        }
        item {
          QuickActionChip(
            icon = Icons.Filled.Download,
            label = "Download Report",
            tag = "quick_download_report",
            onClick = onDownloadReport,
          )
        }
      }
    }

    // 3. Personal Standing + Cycle Totals (side-by-side on wide screens)
    item {
      if (isWideLayout) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          PersonalStandingCard(
            standing = data.currentMemberStanding,
            currency = currency,
            positiveColor = positiveColor,
            negativeColor = negativeColor,
            modifier = Modifier.weight(1f),
          )
          CycleCostBreakdownCard(
            totalBazaar = summary.totalBazaar,
            totalFixed = summary.totalFixed,
            totalDeposits = summary.totalDeposits,
            fixedPerMember = summary.fixedSharePerMember,
            currency = currency,
            modifier = Modifier.weight(1f),
          )
        }
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
          PersonalStandingCard(
            standing = data.currentMemberStanding,
            currency = currency,
            positiveColor = positiveColor,
            negativeColor = negativeColor,
            modifier = Modifier.fillMaxWidth(),
          )
          CycleCostBreakdownCard(
            totalBazaar = summary.totalBazaar,
            totalFixed = summary.totalFixed,
            totalDeposits = summary.totalDeposits,
            fixedPerMember = summary.fixedSharePerMember,
            currency = currency,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
    }

    // 4. Member Standings Preview Header & Roommate Search
    item {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val countText =
            if (memberSearchQuery.isBlank()) "${summary.standings.size}"
            else "${filteredStandings.size}/${summary.standings.size}"
          Text(
            text = "Member Standings ($countText)",
            style = MaterialTheme.typography.titleLarge,
          )
          Text(
            text = "Full Ledger →",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier =
              Modifier.clip(RoundedCornerShape(8.dp))
                .clickable { onNavigateTab(MessTab.LEDGER) }
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("overview_open_ledger"),
          )
        }

        if (summary.standings.isNotEmpty()) {
          OutlinedTextField(
            value = memberSearchQuery,
            onValueChange = { memberSearchQuery = it },
            placeholder = { Text(stringResource(R.string.search_roommates_hint)) },
            leadingIcon = {
              Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
              )
            },
            trailingIcon = {
              if (memberSearchQuery.isNotEmpty()) {
                IconButton(
                  onClick = { memberSearchQuery = "" },
                  modifier =
                    Modifier.minimumInteractiveComponentSize()
                      .testTag("overview_clear_member_search_button"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.clear_search),
                  )
                }
              }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().testTag("overview_member_search_input"),
          )
        }
      }
    }

    if (summary.standings.isEmpty()) {
      item {
        EmptyStateCard(
          icon = Icons.Filled.Group,
          title = "No members yet",
          message = "Add roommates in the Ledger tab or share your invite code to start tracking.",
        )
      }
    } else if (filteredStandings.isEmpty()) {
      item {
        LiquidGlassSurfaceCard(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(20.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "No roommates match \"${memberSearchQuery.trim()}\"",
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text = "Clear the search filter to view all roommates and their expense contributions.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
              onClick = { memberSearchQuery = "" },
              modifier = Modifier.height(48.dp).testTag("overview_reset_member_search"),
            ) {
              Text(stringResource(R.string.clear_search))
            }
          }
        }
      }
    } else {
      items(filteredStandings, key = { it.member.id }) { standing ->
        val contributions =
          contributionMap[standing.member.id]
            ?: MessCalculator.computeMemberContributions(standing.member.id, data.cycleTransactions)
        MemberStandingPreviewRow(
          standing = standing,
          contributions = contributions,
          totalCycleMeals = summary.totalMeals,
          currency = currency,
          positiveColor = positiveColor,
          negativeColor = negativeColor,
          onClick = { onNavigateTab(MessTab.LEDGER) },
          onSendReminderClick = { onSendReminder(standing) },
        )
      }
    }

    if (summary.guestMealRecords.isNotEmpty()) {
      item {
        GuestMealEntriesSectionCard(
          records = summary.guestMealRecords,
          currency = currency,
          mealRate = summary.mealRate,
          sectionTag = "overview_guest_entries_section",
        )
      }
    }
  }
}

@Composable
private fun HeroStatPill(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    color = Color.White.copy(alpha = 0.12f),
    shape = RoundedCornerShape(14.dp),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = Color(0xFFC9F7E2),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle),
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun QuickActionChip(
  icon: ImageVector,
  label: String,
  tag: String,
  onClick: () -> Unit,
) {
  AssistChip(
    onClick = onClick,
    modifier = Modifier.height(48.dp).testTag(tag),
    leadingIcon = {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
    },
    label = { Text(label, style = MaterialTheme.typography.labelLarge) },
  )
}

@Composable
private fun PersonalStandingCard(
  standing: MemberStanding?,
  currency: String,
  positiveColor: Color,
  negativeColor: Color,
  modifier: Modifier = Modifier,
) {
  val shape = RoundedCornerShape(16.dp)
  if (standing == null) {
    LiquidGlassSurfaceCard(
      modifier = modifier,
      shape = shape,
      emphasized = true,
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Your Position", style = MaterialTheme.typography.titleMedium)
          Icon(
            imageVector = Icons.Filled.AccountBalanceWallet,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
          )
        }
        Text(
          text = "Your account is viewing this mess. Add or link a member record in Ledger to track personal meals.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    return
  }

  val isRefund = standing.netBalance >= -0.005
  val statusLabel =
    if (kotlin.math.abs(standing.netBalance) < 0.01) {
      "Settled"
    } else if (isRefund) {
      "Refundable"
    } else {
      "Due Payable"
    }

  // Due payment = Red color fill with white font
  // Refund payment = Metallic green fill with white font
  val cardBackground =
    if (isRefund) {
      Brush.verticalGradient(
        colors =
          listOf(
            Color(0xFF0F8A63),
            Color(0xFF0B6E4F),
            Color(0xFF064E3B),
          )
      )
    } else {
      Brush.verticalGradient(
        colors =
          listOf(
            Color(0xFFD32F2F),
            Color(0xFFB71C1C),
            Color(0xFF7F0000),
          )
      )
    }

  val borderBrush =
    if (isRefund) {
      Brush.linearGradient(
        listOf(
          Color(0xFF6EE7B7).copy(alpha = 0.85f),
          Color(0xFF0F8A63).copy(alpha = 0.65f),
          Color(0xFF022C22).copy(alpha = 0.80f),
        )
      )
    } else {
      Brush.linearGradient(
        listOf(
          Color(0xFFFF8A80).copy(alpha = 0.85f),
          Color(0xFFD32F2F).copy(alpha = 0.65f),
          Color(0xFF450A0A).copy(alpha = 0.80f),
        )
      )
    }

  val sheenColor = Color.White.copy(alpha = 0.22f)

  Box(
    modifier =
      modifier
        .shadow(
          elevation = 6.dp,
          shape = shape,
          ambientColor = if (isRefund) Color(0xFF0B6E4F).copy(alpha = 0.35f) else Color(0xFFC62828).copy(alpha = 0.35f),
          spotColor = if (isRefund) Color(0xFF0B6E4F).copy(alpha = 0.30f) else Color(0xFFC62828).copy(alpha = 0.30f),
        )
        .clip(shape)
        .background(cardBackground)
        .drawBehind {
          drawRect(
            brush =
              Brush.verticalGradient(
                colors = listOf(sheenColor, Color.Transparent),
                endY = size.height * 0.45f,
              )
          )
        }
        .border(width = 1.2.dp, brush = borderBrush, shape = shape),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Your Position",
          style = MaterialTheme.typography.titleMedium,
          color = Color.White,
          fontWeight = FontWeight.SemiBold,
        )
        Icon(
          imageVector = Icons.Filled.AccountBalanceWallet,
          contentDescription = null,
          tint = Color.White.copy(alpha = 0.92f),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
      ) {
        Column {
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.90f),
            fontWeight = FontWeight.Medium,
          )
          Text(
            text = MessCalculator.formatAmount(standing.netBalance, currency),
            style =
              MaterialTheme.typography.headlineMedium.merge(TabularNumberStyle).copy(
                fontWeight = FontWeight.Bold
              ),
            color = Color.White,
          )
        }
        Column(horizontalAlignment = Alignment.End) {
          Text(
            text = "${MessCalculator.formatMeals(standing.totalMeals)} meals",
            style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
            color = Color.White,
            fontWeight = FontWeight.Medium,
          )
          Text(
            text = "Cost ${MessCalculator.formatAmount(standing.totalPayable, currency)}",
            style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
            color = Color.White.copy(alpha = 0.85f),
          )
        }
      }

      MemberMealBreakdownStrip(
        ownMeals = standing.ownMeals,
        guestMeals = standing.guestMeals,
        totalMeals = standing.totalMeals,
        totalCost = standing.totalPayable,
        guestMealCost = standing.guestMealCost,
        currency = currency,
        labelColor = Color.White.copy(alpha = 0.85f),
        valueColor = Color.White,
        containerColor = Color.White.copy(alpha = 0.14f),
        testTagPrefix = "personal_standing",
      )
    }
  }
}

@Composable
private fun CycleCostBreakdownCard(
  totalBazaar: Double,
  totalFixed: Double,
  totalDeposits: Double,
  fixedPerMember: Double,
  currency: String,
  modifier: Modifier = Modifier,
) {
  LiquidGlassSurfaceCard(
    modifier = modifier,
    shape = RoundedCornerShape(16.dp),
    emphasized = true,
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Cycle Summary", style = MaterialTheme.typography.titleMedium)
        Icon(
          imageVector = Icons.Filled.ReceiptLong,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.secondary,
        )
      }
      MetricLine("Total Bazaar (Meal Pool)", MessCalculator.formatAmount(totalBazaar, currency))
      MetricLine("Fixed Utilities (Split)", MessCalculator.formatAmount(totalFixed, currency))
      MetricLine("Fixed Share / Active Member", MessCalculator.formatAmount(fixedPerMember, currency))
      MetricLine("Total Deposits Received", MessCalculator.formatAmount(totalDeposits, currency))
    }
  }
}

@Composable
private fun MetricLine(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
      fontWeight = FontWeight.SemiBold,
    )
  }
}

@Composable
private fun MemberStandingPreviewRow(
  standing: MemberStanding,
  contributions: MemberContributionSummary,
  totalCycleMeals: Double,
  currency: String,
  positiveColor: Color,
  negativeColor: Color,
  onClick: () -> Unit,
  onSendReminderClick: () -> Unit,
) {
  val mealRatio =
    if (totalCycleMeals > 0.0) (standing.totalMeals / totalCycleMeals).toFloat().coerceIn(0f, 1f)
    else 0f
  val hasNegativeBalance = ReminderMessageBuilder.hasNegativeBalance(standing)
  val balanceColor = if (!hasNegativeBalance) positiveColor else negativeColor

  LiquidGlassSurfaceCard(
    modifier =
      Modifier.fillMaxWidth()
        .testTag("overview_member_row_${standing.member.id}")
        .clickable(onClick = onClick),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          val memberDisplayName = standing.member.name.ifBlank { "Unknown member" }
          MemberAvatar(
            name = memberDisplayName,
            photoBase64 = standing.member.avatarBase64,
            size = 36.dp,
          )
          Column {
            Text(
              text = memberDisplayName,
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = "Contributed ${MessCalculator.formatAmount(contributions.totalContributed, currency)}",
              style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        Text(
          text = MessCalculator.formatAmount(standing.netBalance, currency),
          style =
            MaterialTheme.typography.titleMedium.merge(TabularNumberStyle).copy(
              fontWeight = FontWeight.Bold
            ),
          color = balanceColor,
        )
      }

      MemberMealBreakdownStrip(
        ownMeals = standing.ownMeals,
        guestMeals = standing.guestMeals,
        totalMeals = standing.totalMeals,
        totalCost = standing.totalPayable,
        guestMealCost = standing.guestMealCost,
        currency = currency,
        testTagPrefix = "overview_member_${standing.member.id}",
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "Bazaar: ${MessCalculator.formatAmount(contributions.bazaarPaid, currency)}",
          style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = "Fixed: ${MessCalculator.formatAmount(contributions.fixedPaid, currency)}",
          style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = "Deposits: ${MessCalculator.formatAmount(contributions.deposited, currency)}",
          style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      LinearProgressIndicator(
        progress = { mealRatio },
        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
      )

      if (hasNegativeBalance) {
        FilledTonalButton(
          onClick = onSendReminderClick,
          modifier =
            Modifier.fillMaxWidth()
              .height(48.dp)
              .testTag("overview_send_reminder_${standing.member.id}"),
          shape = RoundedCornerShape(12.dp),
          colors =
            ButtonDefaults.filledTonalButtonColors(
              containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
              contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) {
          Icon(
            imageVector = Icons.Filled.NotificationsActive,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.send_reminder))
        }
      }
    }
  }
}

@Composable
fun EmptyStateCard(
  icon: ImageVector,
  title: String,
  message: String,
) {
  LiquidGlassSurfaceCard(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(22.dp),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(36.dp),
      )
      Text(title, style = MaterialTheme.typography.titleMedium)
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
