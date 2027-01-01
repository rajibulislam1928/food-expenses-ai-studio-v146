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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.MessCycle
import com.example.security.MessInputValidator
import com.example.ui.theme.LiquidGlassToggleChip
import com.example.ui.theme.TabularNumberStyle
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val FULL_DATE_DISPLAY_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)
private val DAY_ACCESSIBILITY_FORMAT = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
private val SHORT_CYCLE_FORMAT = DateTimeFormatter.ofPattern("MMM d", Locale.US)

enum class MessDatePickerStep {
  YEAR,
  MONTH,
  CALENDAR,
}

fun clampEpochDayToCycle(candidateEpochDay: Long, cycle: MessCycle?): Long {
  if (cycle == null || cycle.endDateEpochDay < cycle.startDateEpochDay) return candidateEpochDay
  return candidateEpochDay.coerceIn(cycle.startDateEpochDay, cycle.endDateEpochDay)
}

fun isEpochDayInCycle(epochDay: Long, cycle: MessCycle?): Boolean {
  if (cycle == null || cycle.endDateEpochDay < cycle.startDateEpochDay) return true
  return epochDay in cycle.startDateEpochDay..cycle.endDateEpochDay
}

@Composable
fun ThreePartDateHeader(
  date: LocalDate,
  tagPrefix: String,
  onOpenStep: (MessDatePickerStep) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    DateHeaderPartChip(
      caption = "Year",
      value = date.year.toString(),
      testTag = "${tagPrefix}_header_year",
      onClick = { onOpenStep(MessDatePickerStep.YEAR) },
      modifier = Modifier.weight(1f),
    )
    DateHeaderPartChip(
      caption = "Month",
      value = date.month.getDisplayName(TextStyle.SHORT, Locale.US),
      testTag = "${tagPrefix}_header_month",
      onClick = { onOpenStep(MessDatePickerStep.MONTH) },
      modifier = Modifier.weight(1f),
    )
    DateHeaderPartChip(
      caption = "Date",
      value = date.dayOfMonth.toString(),
      testTag = "${tagPrefix}_header_day",
      onClick = { onOpenStep(MessDatePickerStep.CALENDAR) },
      modifier = Modifier.weight(1f),
    )
  }
}

@Composable
private fun DateHeaderPartChip(
  caption: String,
  value: String,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
    modifier = modifier.height(48.dp).testTag(testTag),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column {
        Text(
          text = caption,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = value,
          style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
        )
      }
      Icon(
        imageVector = Icons.Filled.ArrowDropDown,
        contentDescription = "Choose $caption",
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}

@Composable
fun MessDatePickerDialog(
  selectedEpochDay: Long,
  initialStep: MessDatePickerStep = MessDatePickerStep.CALENDAR,
  tagPrefix: String = "date",
  confirmButtonLabel: String? = null,
  minEpochDay: Long = MessInputValidator.MIN_EPOCH_DAY,
  maxEpochDay: Long = MessInputValidator.MAX_EPOCH_DAY,
  todayEpochDay: Long = LocalDate.now().toEpochDay(),
  onDismiss: () -> Unit,
  onConfirmDate: (Long) -> Unit,
) {
  val safeMin = minOf(minEpochDay, maxEpochDay)
  val safeMax = maxOf(minEpochDay, maxEpochDay)
  val minDate = remember(safeMin) { LocalDate.ofEpochDay(safeMin) }
  val maxDate = remember(safeMax) { LocalDate.ofEpochDay(safeMax) }
  val clampedInitial = selectedEpochDay.coerceIn(safeMin, safeMax)

  var draftDate by
    remember(clampedInitial, safeMin, safeMax) {
      mutableStateOf(LocalDate.ofEpochDay(clampedInitial))
    }
  var displayedYearMonth by
    remember(clampedInitial, safeMin, safeMax) {
      mutableStateOf(YearMonth.from(LocalDate.ofEpochDay(clampedInitial)))
    }
  var activeStep by remember(clampedInitial, initialStep) { mutableStateOf(initialStep) }

  val resolvedConfirmLabel = confirmButtonLabel ?: stringResource(R.string.confirm_date)

  fun clampDate(candidate: LocalDate): LocalDate =
    when {
      candidate.isBefore(minDate) -> minDate
      candidate.isAfter(maxDate) -> maxDate
      else -> candidate
    }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      tonalElevation = 6.dp,
      color = MaterialTheme.colorScheme.surface,
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .widthIn(max = 368.dp)
          .testTag("${tagPrefix}_picker_dialog"),
    ) {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Select Date",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          TextButton(
            onClick = {
              val todayDate = clampDate(LocalDate.ofEpochDay(todayEpochDay))
              draftDate = todayDate
              displayedYearMonth = YearMonth.from(todayDate)
              activeStep = MessDatePickerStep.CALENDAR
            },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            modifier = Modifier.height(32.dp).testTag("${tagPrefix}_picker_today"),
          ) {
            Text("Today")
          }
        }

        Text(
          text = draftDate.format(FULL_DATE_DISPLAY_FORMAT),
          style = MaterialTheme.typography.titleLarge.merge(TabularNumberStyle),
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
        )

        // 3 directly tappable header tabs inside the picker: Year, Month, Date
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PickerStepTab(
            label = draftDate.year.toString(),
            selected = activeStep == MessDatePickerStep.YEAR,
            testTag = "${tagPrefix}_picker_year",
            onClick = { activeStep = MessDatePickerStep.YEAR },
            modifier = Modifier.weight(1f),
          )
          PickerStepTab(
            label = draftDate.month.getDisplayName(TextStyle.SHORT, Locale.US),
            selected = activeStep == MessDatePickerStep.MONTH,
            testTag = "${tagPrefix}_picker_month",
            onClick = { activeStep = MessDatePickerStep.MONTH },
            modifier = Modifier.weight(1f),
          )
          PickerStepTab(
            label = draftDate.dayOfMonth.toString(),
            selected = activeStep == MessDatePickerStep.CALENDAR,
            testTag = "${tagPrefix}_picker_day",
            onClick = {
              displayedYearMonth = YearMonth.from(draftDate)
              activeStep = MessDatePickerStep.CALENDAR
            },
            modifier = Modifier.weight(1f),
          )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Box(modifier = Modifier.fillMaxWidth().height(238.dp)) {
          when (activeStep) {
            MessDatePickerStep.YEAR -> {
              val years = remember(minDate.year, maxDate.year) { (minDate.year..maxDate.year).toList() }
              val targetIndex = (displayedYearMonth.year - minDate.year).coerceIn(0, (years.size - 1).coerceAtLeast(0))
              val gridState =
                rememberLazyGridState(initialFirstVisibleItemIndex = (targetIndex - 3).coerceAtLeast(0))
              LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = gridState,
                contentPadding = PaddingValues(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().height(238.dp).testTag("${tagPrefix}_picker_year_grid"),
              ) {
                items(years, key = { it }) { year ->
                  val isSelected = year == draftDate.year
                  Surface(
                    onClick = {
                      val clampedMonth =
                        clampDate(
                          LocalDate.of(
                            year,
                            displayedYearMonth.month,
                            minOf(draftDate.dayOfMonth, YearMonth.of(year, displayedYearMonth.month).lengthOfMonth()),
                          )
                        )
                      draftDate = clampedMonth
                      displayedYearMonth = YearMonth.from(clampedMonth)
                      activeStep = MessDatePickerStep.MONTH
                    },
                    shape = RoundedCornerShape(12.dp),
                    color =
                      if (isSelected) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.height(44.dp).testTag("${tagPrefix}_picker_year_$year"),
                  ) {
                    Box(contentAlignment = Alignment.Center) {
                      Text(
                        text = year.toString(),
                        style = MaterialTheme.typography.titleSmall.merge(TabularNumberStyle),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color =
                          if (isSelected) MaterialTheme.colorScheme.onPrimary
                          else MaterialTheme.colorScheme.onSurface,
                      )
                    }
                  }
                }
              }
            }

            MessDatePickerStep.MONTH -> {
              Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().height(36.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  IconButton(
                    onClick = {
                      val prevYear = (displayedYearMonth.year - 1).coerceAtLeast(minDate.year)
                      displayedYearMonth = displayedYearMonth.withYear(prevYear)
                    },
                    enabled = displayedYearMonth.year > minDate.year,
                    modifier = Modifier.size(36.dp),
                  ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous year")
                  }
                  TextButton(onClick = { activeStep = MessDatePickerStep.YEAR }) {
                    Text(
                      text = displayedYearMonth.year.toString(),
                      style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle),
                      fontWeight = FontWeight.Bold,
                    )
                  }
                  IconButton(
                    onClick = {
                      val nextYear = (displayedYearMonth.year + 1).coerceAtMost(maxDate.year)
                      displayedYearMonth = displayedYearMonth.withYear(nextYear)
                    },
                    enabled = displayedYearMonth.year < maxDate.year,
                    modifier = Modifier.size(36.dp),
                  ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next year")
                  }
                }

                val months = Month.entries
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  months.chunked(3).forEach { rowMonths ->
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      rowMonths.forEach { month ->
                        val ym = YearMonth.of(displayedYearMonth.year, month)
                        val monthEnabled =
                          !ym.atEndOfMonth().isBefore(minDate) && !ym.atDay(1).isAfter(maxDate)
                        val isSelected =
                          displayedYearMonth.year == draftDate.year && month == draftDate.month
                        val fullMonthName = month.getDisplayName(TextStyle.FULL, Locale.US)
                        Surface(
                          onClick = {
                            val updated =
                              clampDate(
                                LocalDate.of(
                                  ym.year,
                                  month,
                                  minOf(draftDate.dayOfMonth, ym.lengthOfMonth()),
                                )
                              )
                            draftDate = updated
                            displayedYearMonth = YearMonth.from(updated)
                            activeStep = MessDatePickerStep.CALENDAR
                          },
                          enabled = monthEnabled,
                          shape = RoundedCornerShape(12.dp),
                          color =
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                          modifier =
                            Modifier.weight(1f)
                              .height(42.dp)
                              .semantics { contentDescription = fullMonthName }
                              .testTag("${tagPrefix}_picker_month_${month.value}"),
                        ) {
                          Box(contentAlignment = Alignment.Center) {
                            Text(
                              text = month.getDisplayName(TextStyle.SHORT, Locale.US),
                              style = MaterialTheme.typography.titleSmall,
                              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                              color =
                                when {
                                  isSelected -> MaterialTheme.colorScheme.onPrimary
                                  monthEnabled -> MaterialTheme.colorScheme.onSurface
                                  else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                            )
                          }
                        }
                      }
                    }
                  }
                }
              }
            }

            MessDatePickerStep.CALENDAR -> {
              Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().height(36.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  IconButton(
                    onClick = { displayedYearMonth = displayedYearMonth.minusMonths(1) },
                    enabled = displayedYearMonth.isAfter(YearMonth.from(minDate)),
                    modifier = Modifier.size(36.dp).testTag("${tagPrefix}_picker_prev_month"),
                  ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
                  }
                  TextButton(onClick = { activeStep = MessDatePickerStep.MONTH }) {
                    Text(
                      text =
                        "${displayedYearMonth.month.getDisplayName(TextStyle.FULL, Locale.US)} ${displayedYearMonth.year}",
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.SemiBold,
                    )
                  }
                  IconButton(
                    onClick = { displayedYearMonth = displayedYearMonth.plusMonths(1) },
                    enabled = displayedYearMonth.isBefore(YearMonth.from(maxDate)),
                    modifier = Modifier.size(36.dp).testTag("${tagPrefix}_picker_next_month"),
                  ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
                  }
                }

                // Weekday headers Sun .. Sat
                Row(modifier = Modifier.fillMaxWidth()) {
                  listOf("S", "M", "T", "W", "T", "F", "S").forEach { dow ->
                    Text(
                      text = dow,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      textAlign = TextAlign.Center,
                      modifier = Modifier.weight(1f),
                    )
                  }
                }

                val firstOfMonth = displayedYearMonth.atDay(1)
                val leadingBlankCells = firstOfMonth.dayOfWeek.value % 7
                val daysInMonth = displayedYearMonth.lengthOfMonth()
                val totalCells = 42 // Fixed 6-week grid keeps height constant across months
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  for (week in 0 until 6) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                      for (col in 0 until 7) {
                        val cellIndex = week * 7 + col
                        val dayNum = cellIndex - leadingBlankCells + 1
                        if (cellIndex >= totalCells || dayNum !in 1..daysInMonth) {
                          Spacer(modifier = Modifier.weight(1f).height(28.dp))
                        } else {
                          val cellDate = displayedYearMonth.atDay(dayNum)
                          val inBounds = !cellDate.isBefore(minDate) && !cellDate.isAfter(maxDate)
                          val isSelected = cellDate == draftDate
                          val isToday = cellDate.toEpochDay() == todayEpochDay
                          val fullDesc = cellDate.format(DAY_ACCESSIBILITY_FORMAT)
                          Box(
                            contentAlignment = Alignment.Center,
                            modifier =
                              Modifier.weight(1f)
                                .height(28.dp)
                                .padding(1.dp)
                                .clip(CircleShape)
                                .background(
                                  when {
                                    isSelected -> MaterialTheme.colorScheme.primary
                                    else -> androidx.compose.ui.graphics.Color.Transparent
                                  }
                                )
                                .then(
                                  if (!isSelected && isToday) {
                                    Modifier.border(
                                      width = 1.dp,
                                      color = MaterialTheme.colorScheme.primary,
                                      shape = CircleShape,
                                    )
                                  } else {
                                    Modifier
                                  }
                                )
                                .clickable(enabled = inBounds) {
                                  draftDate = cellDate
                                  displayedYearMonth = YearMonth.from(cellDate)
                                }
                                .semantics { contentDescription = fullDesc }
                                .testTag("${tagPrefix}_picker_day_$cellDate"),
                          ) {
                            Text(
                              text = dayNum.toString(),
                              style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
                              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                              color =
                                when {
                                  isSelected -> MaterialTheme.colorScheme.onPrimary
                                  inBounds -> MaterialTheme.colorScheme.onSurface
                                  else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                },
                            )
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          TextButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("${tagPrefix}_cancel_date_button"),
          ) {
            Text("Cancel")
          }
          Spacer(modifier = Modifier.width(8.dp))
          Button(
            onClick = { onConfirmDate(draftDate.toEpochDay()) },
            modifier = Modifier.testTag("${tagPrefix}_confirm_date_button"),
          ) {
            Text(resolvedConfirmLabel)
          }
        }
      }
    }
  }
}

@Composable
private fun PickerStepTab(
  label: String,
  selected: Boolean,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(10.dp),
    color =
      if (selected) MaterialTheme.colorScheme.primaryContainer
      else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    modifier = modifier.height(34.dp).testTag(testTag),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color =
          if (selected) MaterialTheme.colorScheme.onPrimaryContainer
          else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
      )
    }
  }
}

@Composable
fun CycleDatePickerSection(
  selectedEpochDay: Long,
  activeCycle: MessCycle?,
  onDateSelected: (Long) -> Unit,
  tagPrefix: String = "tx",
  todayEpochDay: Long = LocalDate.now().toEpochDay(),
  title: String = "Expense Date",
) {
  val today = todayEpochDay
  val yesterday = today - 1L

  var pickerStep by remember { mutableStateOf<MessDatePickerStep?>(null) }

  val selectedDate =
    remember(selectedEpochDay) {
      LocalDate.ofEpochDay(
        selectedEpochDay.coerceIn(MessInputValidator.MIN_EPOCH_DAY, MessInputValidator.MAX_EPOCH_DAY)
      )
    }
  val formattedSelected = remember(selectedDate) { selectedDate.format(FULL_DATE_DISPLAY_FORMAT) }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(title, style = MaterialTheme.typography.labelLarge)
      if (activeCycle != null && activeCycle.endDateEpochDay >= activeCycle.startDateEpochDay) {
        val startStr = LocalDate.ofEpochDay(activeCycle.startDateEpochDay).format(SHORT_CYCLE_FORMAT)
        val endStr = LocalDate.ofEpochDay(activeCycle.endDateEpochDay).format(SHORT_CYCLE_FORMAT)
        Text(
          text = "Cycle: $startStr – $endStr",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      LiquidGlassToggleChip(
        selected = selectedEpochDay == today,
        onClick = { onDateSelected(today) },
        label = { Text("Today") },
        modifier = Modifier.height(48.dp).testTag("${tagPrefix}_date_today"),
      )
      LiquidGlassToggleChip(
        selected = selectedEpochDay == yesterday,
        onClick = { onDateSelected(yesterday) },
        label = { Text("Yesterday") },
        modifier = Modifier.height(48.dp).testTag("${tagPrefix}_date_yesterday"),
      )
      OutlinedButton(
        onClick = { pickerStep = MessDatePickerStep.CALENDAR },
        modifier = Modifier.weight(1f).height(48.dp).testTag("${tagPrefix}_pick_date_button"),
        shape = RoundedCornerShape(12.dp),
      ) {
        Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = formattedSelected,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    ThreePartDateHeader(
      date = selectedDate,
      tagPrefix = tagPrefix,
      onOpenStep = { step -> pickerStep = step },
    )
  }

  pickerStep?.let { step ->
    MessDatePickerDialog(
      selectedEpochDay = selectedEpochDay,
      initialStep = step,
      tagPrefix = tagPrefix,
      todayEpochDay = todayEpochDay,
      onDismiss = { pickerStep = null },
      onConfirmDate = { pickedDay ->
        onDateSelected(pickedDay)
        pickerStep = null
      },
    )
  }
}
