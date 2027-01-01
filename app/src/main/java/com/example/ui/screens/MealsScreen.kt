package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.CycleStatus
import com.example.data.model.MealEntry
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.domain.MemberStanding
import com.example.domain.MessCalculator
import com.example.ui.MessDashboardData
import com.example.ui.theme.LiquidGlassSurfaceCard
import com.example.ui.theme.TabularNumberStyle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun MealsScreen(
  data: MessDashboardData,
  selectedDateEpochDay: Long,
  onSelectDate: (Long) -> Unit,
  onUpdateMeal: (
    memberId: String,
    dateEpochDay: Long,
    lunch: Double,
    dinner: Double,
    guestMeals: Double,
  ) -> Unit,
  onCopyYesterday: (Long) -> Unit,
  onMarkStandardDay: (Long) -> Unit,
) {
  val selectedDate = LocalDate.ofEpochDay(selectedDateEpochDay)
  val todayEpochDay = LocalDate.now().toEpochDay()
  var datePickerStep by remember(selectedDateEpochDay) { mutableStateOf<MessDatePickerStep?>(null) }
  val isClosed = data.activeCycle?.status == CycleStatus.CLOSED.name
  val canEdit =
    if (data.activeGroup.editPermissionsInitialized) data.currentUserId in data.activeGroup.editorUids
    else data.currentUserId in data.activeGroup.memberUids

  val mealsForDate =
    remember(data.cycleMeals, selectedDateEpochDay) {
      data.cycleMeals.filter { it.dateEpochDay == selectedDateEpochDay }.associateBy { it.memberId }
    }
  val dayTotalMeals = mealsForDate.values.sumOf { it.totalMeals() }
  val guestRecordsForDate =
    remember(data.summary.guestMealRecords, selectedDateEpochDay) {
      data.summary.guestMealRecords.filter { it.dateEpochDay == selectedDateEpochDay }
    }
  val expensesForDate =
    remember(data.cycleTransactions, selectedDateEpochDay) {
      data.cycleTransactions.filter { it.dateEpochDay == selectedDateEpochDay }
    }
  val standingsByMemberId = data.summary.standings.associateBy { it.member.id }
  val currency = data.activeGroup.currencySymbol
  val mealRate = data.summary.mealRate

  val weekDays = (-3L..3L).map { offset -> selectedDateEpochDay + offset }
  val mealsByDay =
    remember(data.cycleMeals) {
      data.cycleMeals.groupBy { it.dateEpochDay }.mapValues { (_, list) ->
        list.sumOf { it.totalMeals() }
      }
    }

  datePickerStep?.let { step ->
    MessDatePickerDialog(
      selectedEpochDay = selectedDateEpochDay,
      initialStep = step,
      tagPrefix = "meals",
      todayEpochDay = todayEpochDay,
      onDismiss = { datePickerStep = null },
      onConfirmDate = { pickedDay ->
        onSelectDate(pickedDay)
        datePickerStep = null
      },
    )
  }

  LazyColumn(
    modifier = Modifier.fillMaxSize().testTag("meals_list"),
    contentPadding = PaddingValues(14.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    // 1. Date Header & Day Total
    item {
      LiquidGlassSurfaceCard(
        shape = RoundedCornerShape(16.dp),
        emphasized = true,
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            IconButton(
              onClick = { onSelectDate(selectedDateEpochDay - 1) },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("meals_prev_day"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = "Previous day",
              )
            }

            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              modifier =
                Modifier.weight(1f)
                  .clip(RoundedCornerShape(10.dp))
                  .clickable { datePickerStep = MessDatePickerStep.CALENDAR }
                  .padding(vertical = 4.dp),
            ) {
              Text(
                text = selectedDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("meals_selected_date_label"),
              )
              Text(
                text = "Day Total: ${MessCalculator.formatMeals(dayTotalMeals)} meals",
                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("meals_day_total_label"),
              )
            }

            IconButton(
              onClick = { onSelectDate(selectedDateEpochDay + 1) },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("meals_next_day"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Next day",
              )
            }
          }

          // 3 tappable date header parts: Year, Month, Date/day grid jump
          ThreePartDateHeader(
            date = selectedDate,
            tagPrefix = "meals",
            onOpenStep = { step -> datePickerStep = step },
          )

          LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(weekDays) { dayEpoch ->
              val d = LocalDate.ofEpochDay(dayEpoch)
              val isSelected = dayEpoch == selectedDateEpochDay
              val isToday = dayEpoch == todayEpochDay
              val dayCount = mealsByDay[dayEpoch] ?: 0.0
              Surface(
                shape = RoundedCornerShape(14.dp),
                color =
                  when {
                    isSelected -> MaterialTheme.colorScheme.primary
                    isToday -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                  },
                modifier =
                  Modifier.width(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelectDate(dayEpoch) },
              ) {
                Column(
                  modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                  Text(
                    text = d.format(DateTimeFormatter.ofPattern("EEE", Locale.US)),
                    style = MaterialTheme.typography.labelSmall,
                    color =
                      if (isSelected) MaterialTheme.colorScheme.onPrimary
                      else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = d.dayOfMonth.toString(),
                    style = MaterialTheme.typography.titleSmall.merge(TabularNumberStyle),
                    color =
                      if (isSelected) MaterialTheme.colorScheme.onPrimary
                      else MaterialTheme.colorScheme.onSurface,
                  )
                  Text(
                    text = MessCalculator.formatMeals(dayCount),
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                    color =
                      if (isSelected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                      else MaterialTheme.colorScheme.primary,
                  )
                }
              }
            }
          }

          if (!isClosed && canEdit && data.members.isNotEmpty()) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              OutlinedButton(
                onClick = { onCopyYesterday(selectedDateEpochDay) },
                modifier = Modifier.weight(1f).height(48.dp).testTag("copy_yesterday_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.ContentCopy,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy Yesterday", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              FilledTonalButton(
                onClick = { onMarkStandardDay(selectedDateEpochDay) },
                modifier = Modifier.weight(1f).height(48.dp).testTag("mark_all_standard_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.DoneAll,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Mark All L+D", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
      }
    }

    if (data.members.isEmpty()) {
      item {
        EmptyStateCard(
          icon = Icons.Filled.Group,
          title = "No members in this mess",
          message = "Add members in the Ledger tab to begin logging daily meals.",
        )
      }
    } else {
      items(data.members, key = { it.id }) { member ->
        val entry = mealsForDate[member.id] ?: MealEntry(memberId = member.id, dateEpochDay = selectedDateEpochDay)
        val standing = standingsByMemberId[member.id]
        val updatedByName =
          entry.updatedByUid.takeIf { it.isNotBlank() }?.let { uid ->
            MessCalculator.resolveActorName(
              uid = uid,
              members = data.members,
              currentUserId = data.currentUserId,
              currentUserDisplayName = data.userProfile?.displayName.orEmpty(),
            )
          }
        MemberMealCard(
          member = member,
          entry = entry,
          standing = standing,
          mealRate = mealRate,
          currency = currency,
          updatedByName = updatedByName,
          isReadOnly = isClosed || !canEdit || member.isRemoved,
          onUpdate = { l, d, g ->
            onUpdateMeal(member.id, selectedDateEpochDay, l, d, g)
          },
        )
      }
    }

    if (guestRecordsForDate.isNotEmpty()) {
      item {
        GuestMealEntriesSectionCard(
          records = guestRecordsForDate,
          currency = currency,
          mealRate = mealRate,
          sectionTag = "meals_guest_entries_section",
        )
      }
    }

    item {
      MealsDayExpensesSectionCard(
        selectedDate = selectedDate,
        expenses = expensesForDate,
        currency = currency,
      )
    }
  }
}

@Composable
private fun MealsDayExpensesSectionCard(
  selectedDate: LocalDate,
  expenses: List<MessTransaction>,
  currency: String,
) {
  val total = expenses.sumOf { it.amount }
  val formattedDate =
    remember(selectedDate) {
      selectedDate.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
    }

  LiquidGlassSurfaceCard(
    modifier = Modifier.fillMaxWidth().testTag("meals_day_expenses_section"),
    shape = RoundedCornerShape(16.dp),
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
          text = "Expenses ($formattedDate)",
          style = MaterialTheme.typography.titleSmall,
        )
        Text(
          text = "${expenses.size} entries · ${MessCalculator.formatAmount(total, currency)}",
          style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.testTag("meals_day_expenses_total"),
        )
      }
      if (expenses.isEmpty()) {
        Text(
          text = "No expenses logged on $formattedDate.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("meals_day_expenses_empty"),
        )
      } else {
        expenses.forEach { tx ->
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = tx.title,
              style = MaterialTheme.typography.bodyMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = MessCalculator.formatAmount(tx.amount, currency),
              style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MemberMealCard(
  member: MessMember,
  entry: MealEntry,
  standing: MemberStanding?,
  mealRate: Double,
  currency: String,
  updatedByName: String?,
  isReadOnly: Boolean,
  onUpdate: (Double, Double, Double) -> Unit,
) {
  val total = entry.totalMeals()
  val memberDisplayName = member.name.ifBlank { "Unknown member" }

  LiquidGlassSurfaceCard(
    modifier = Modifier.fillMaxWidth().testTag("meals_member_row_${member.id}"),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.weight(1f),
        ) {
          MemberAvatar(
            name = memberDisplayName,
            photoBase64 = member.avatarBase64,
            size = 36.dp,
          )
          Column {
            Text(
              text = memberDisplayName,
              style = MaterialTheme.typography.titleMedium,
            )
            if (!updatedByName.isNullOrBlank()) {
              Text(
                text = "Updated by $updatedByName",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("meal_updated_by_${member.id}"),
              )
            }
            if (member.isRemoved) {
              Text(
                text = "Removed from group · past entries retained",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else if (!member.isActive) {
              Text(
                text = "Inactive for fixed bills",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
        Surface(
          color =
            if (total > 0.0) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(10.dp),
        ) {
          Text(
            text = "${MessCalculator.formatMeals(total)} meals",
            style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
            color =
              if (total > 0.0) MaterialTheme.colorScheme.onPrimaryContainer
              else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        MealStepperCell(
          label = "Lunch",
          value = entry.lunch,
          enabled = !isReadOnly,
          tagPrefix = "meal_l_${member.id}",
          onDelta = { delta ->
            val next = (entry.lunch + delta).coerceIn(0.0, 20.0)
            onUpdate(next, entry.dinner, entry.guestMeals)
          },
          modifier = Modifier.weight(1f),
        )
        MealStepperCell(
          label = "Dinner",
          value = entry.dinner,
          enabled = !isReadOnly,
          tagPrefix = "meal_d_${member.id}",
          onDelta = { delta ->
            val next = (entry.dinner + delta).coerceIn(0.0, 20.0)
            onUpdate(entry.lunch, next, entry.guestMeals)
          },
          modifier = Modifier.weight(1f),
        )
      }

      val guestDayCost = entry.guestMealsCount() * mealRate
      MealStepperCell(
        label = "Guest",
        subtitle =
          if (entry.guestMealsCount() > 0.0) {
            "Cost ${MessCalculator.formatAmount(guestDayCost, currency)} (${MessCalculator.formatGuestMealCount(entry.guestMealsCount())})"
          } else null,
        value = entry.guestMeals,
        enabled = !isReadOnly,
        tagPrefix = "meal_g_${member.id}",
        onDelta = { delta ->
          val next = (entry.guestMeals + delta).coerceIn(0.0, 50.0)
          onUpdate(entry.lunch, entry.dinner, next)
        },
        modifier = Modifier.fillMaxWidth(),
      )

      if (standing != null) {
        MemberMealBreakdownStrip(
          ownMeals = standing.ownMeals,
          guestMeals = standing.guestMeals,
          totalMeals = standing.totalMeals,
          totalCost = standing.totalPayable,
          guestMealCost = standing.guestMealCost,
          currency = currency,
          testTagPrefix = "meals_member_${member.id}",
        )
      }
    }
  }
}

@Composable
private fun MealStepperCell(
  label: String,
  value: Double,
  enabled: Boolean,
  tagPrefix: String,
  onDelta: (Double) -> Unit,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = { onDelta(-1.0) },
          enabled = enabled && value > 0.0,
          modifier = Modifier.size(48.dp).testTag("${tagPrefix}_dec"),
        ) {
          Icon(
            imageVector = Icons.Filled.Remove,
            contentDescription = "Decrease $label",
            modifier = Modifier.size(18.dp),
          )
        }
        Text(
          text = MessCalculator.formatMeals(value),
          style =
            MaterialTheme.typography.titleMedium.merge(TabularNumberStyle).copy(
              fontWeight = FontWeight.Bold
            ),
        )
        IconButton(
          onClick = { onDelta(1.0) },
          enabled = enabled,
          modifier = Modifier.size(48.dp).testTag("${tagPrefix}_inc"),
        ) {
          Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = "Increase $label",
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }
  }
}
