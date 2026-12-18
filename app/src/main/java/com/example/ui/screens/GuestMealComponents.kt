package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.GuestMealRecord
import com.example.domain.MessCalculator
import com.example.ui.theme.LiquidGlassSurfaceCard
import com.example.ui.theme.TabularNumberStyle

/**
 * Displays a member's separated meal breakdown (`Own`, `Guest`, `Total`, and `Total Cost`)
 * consistently across Meals, Overview, and Ledger cards.
 */
@Composable
internal fun MemberMealBreakdownStrip(
  ownMeals: Double,
  guestMeals: Double,
  totalMeals: Double,
  totalCost: Double,
  currency: String,
  guestMealCost: Double = 0.0,
  labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
  valueColor: Color = MaterialTheme.colorScheme.onSurface,
  containerColor: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f),
  testTagPrefix: String? = null,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    color = containerColor,
    shape = RoundedCornerShape(12.dp),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        MealBreakdownCell(
          label = "Own",
          value = MessCalculator.formatMeals(ownMeals),
          labelColor = labelColor,
          valueColor = valueColor,
          tag = testTagPrefix?.let { "${it}_own_meals" },
        )
        MealBreakdownCell(
          label = "Guest",
          value = MessCalculator.formatMeals(guestMeals),
          labelColor = labelColor,
          valueColor = valueColor,
          tag = testTagPrefix?.let { "${it}_guest_meals" },
        )
        MealBreakdownCell(
          label = "Total",
          value = MessCalculator.formatMeals(totalMeals),
          labelColor = labelColor,
          valueColor = valueColor,
          tag = testTagPrefix?.let { "${it}_total_meals" },
        )
        MealBreakdownCell(
          label = "Total Cost",
          value = MessCalculator.formatAmount(totalCost, currency),
          labelColor = labelColor,
          valueColor = valueColor,
          horizontalAlignment = Alignment.End,
          tag = testTagPrefix?.let { "${it}_total_cost" },
        )
      }
      if (guestMeals > 0.0) {
        Text(
          text =
            "Guest share: ${MessCalculator.formatGuestMealCount(guestMeals)} (${MessCalculator.formatAmount(guestMealCost, currency)})",
          style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
          color = labelColor,
        )
      }
    }
  }
}

@Composable
private fun MealBreakdownCell(
  label: String,
  value: String,
  labelColor: Color,
  valueColor: Color,
  horizontalAlignment: Alignment.Horizontal = Alignment.Start,
  tag: String? = null,
) {
  Column(horizontalAlignment = horizontalAlignment) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = labelColor,
      maxLines = 1,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
        fontWeight = FontWeight.SemiBold,
      ),
      color = valueColor,
      maxLines = 1,
      modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
    )
  }
}

/**
 * Displays every guest meal entry in the cycle with date, guest meal count, attribution
 * (`Guest derived from: <Member>` or `Added by: Unknown member`), and guest meal cost.
 */
@Composable
internal fun GuestMealEntriesSectionCard(
  records: List<GuestMealRecord>,
  currency: String,
  mealRate: Double,
  sectionTag: String = "guest_meal_entries_section",
  title: String = "Guest Meal Entries",
  modifier: Modifier = Modifier,
) {
  if (records.isEmpty()) return
  val totalGuestMeals = records.sumOf { it.guestMeals }
  val totalGuestCost = records.sumOf { it.guestCost }

  LiquidGlassSurfaceCard(
    modifier = modifier.fillMaxWidth().testTag(sectionTag),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = Icons.Filled.GroupAdd,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = "$title (${records.size})",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text =
            "${MessCalculator.formatGuestMealCount(totalGuestMeals)} · ${MessCalculator.formatAmount(totalGuestCost, currency)}",
          style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.primary,
        )
      }

      records.forEachIndexed { index, record ->
        if (index > 0) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        }
        val dateText = MessCalculator.formatEpochDay(record.dateEpochDay)
        val countText = MessCalculator.formatGuestMealCount(record.guestMeals)
        val attributionText = MessCalculator.formatGuestAttribution(record.memberName)
        val costAmount = MessCalculator.formatAmount(record.guestCost, currency)
        val payerLabel =
          if (!record.memberName.isNullOrBlank()) "Taken from ${record.memberName}"
          else "Guest meal cost"

        Row(
          modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = "$dateText · $countText",
              style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle).copy(
                fontWeight = FontWeight.SemiBold,
              ),
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = attributionText,
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text =
                "$payerLabel · ${MessCalculator.formatMeals(record.guestMeals)} × ${MessCalculator.formatAmount(mealRate, currency)}/meal",
              style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Text(
            text = costAmount,
            style = MaterialTheme.typography.titleSmall.merge(TabularNumberStyle).copy(
              fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 10.dp),
          )
        }
      }
    }
  }
}
