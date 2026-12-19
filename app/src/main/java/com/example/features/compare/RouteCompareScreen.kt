package com.example.features.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.model.ComparisonWinner
import com.example.core.model.PopRouteDelta
import com.example.core.model.RouteSnapshot
import com.example.core.model.RouteTagPreset
import com.example.core.network.RouteComparisonCalculator
import com.example.core.util.NumberFormatter
import com.example.features.home.MeasurementTypePill
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.LocalActiveLocale
import com.example.shared.PredictiveBackScaleContainer
import com.example.ui.theme.LocalRadarColors
import kotlinx.collections.immutable.ImmutableList
import kotlin.math.abs

@Composable
fun RouteCompareScreen(
  snapshots: ImmutableList<RouteSnapshot>,
  hasScannedPops: Boolean,
  usePersianDigits: Boolean,
  onSaveSnapshot: (String, RouteTagPreset) -> Unit,
  onDeleteSnapshot: (Long) -> Unit,
  onBack: () -> Unit
) {
  val colors = LocalRadarColors.current
  val localeInfo = LocalActiveLocale.current

  var selectedPreset by remember { mutableStateOf(RouteTagPreset.WIFI) }
  val presetDefaultLabel = stringResource(selectedPreset.labelRes)
  var customTagText by remember { mutableStateOf("") }

  var baselineId by remember { mutableStateOf<Long?>(null) }
  var candidateId by remember { mutableStateOf<Long?>(null) }

  LaunchedEffect(snapshots) {
    if (snapshots.isNotEmpty()) {
      if (baselineId == null || snapshots.none { it.id == baselineId }) {
        baselineId = snapshots.getOrNull(1)?.id ?: snapshots.first().id
      }
      if (candidateId == null || snapshots.none { it.id == candidateId }) {
        candidateId = snapshots.first().id
      }
    }
  }

  val baseline = snapshots.firstOrNull { it.id == baselineId }
  val candidate = snapshots.firstOrNull { it.id == candidateId }
  val comparison = remember(baseline, candidate) {
    if (baseline != null && candidate != null && baseline.id != candidate.id) {
      RouteComparisonCalculator.compare(baseline, candidate)
    } else {
      null
    }
  }

  PredictiveBackScaleContainer(
    enabled = true,
    onBack = onBack
  ) {
  CyberBackground {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("compare_back_button")
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            tint = colors.textPrimary
          )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.compare_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary
          )
          Text(
            text = stringResource(R.string.compare_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
          )
        }
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        // 1. Tag & Save Current Scan Card
        item(key = "save_profile_card") {
          GlassCard(modifier = Modifier.fillMaxWidth(), glowColor = colors.accentCyan) {
            Column(modifier = Modifier.padding(16.dp)) {
              Text(
                text = stringResource(R.string.compare_save_section),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary
              )
              Spacer(modifier = Modifier.height(10.dp))

              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                RouteTagPreset.entries.forEach { preset ->
                  val isSelected = selectedPreset == preset
                  Box(
                    modifier = Modifier
                      .clip(RoundedCornerShape(50))
                      .background(
                        if (isSelected) colors.accentCyan.copy(alpha = 0.22f) else colors.glassSurface
                      )
                      .border(
                        width = 1.dp,
                        color = if (isSelected) colors.accentCyan else colors.glassBorderStart.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(50)
                      )
                      .clickable { selectedPreset = preset }
                      .padding(horizontal = 12.dp, vertical = 6.dp)
                  ) {
                    Text(
                      text = stringResource(preset.labelRes),
                      style = MaterialTheme.typography.labelMedium,
                      color = if (isSelected) colors.accentCyan else colors.textSecondary,
                      fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                  }
                }
              }

              Spacer(modifier = Modifier.height(10.dp))

              OutlinedTextField(
                value = customTagText,
                onValueChange = { customTagText = it },
                placeholder = {
                  Text(
                    text = stringResource(R.string.compare_tag_hint, presetDefaultLabel),
                    style = MaterialTheme.typography.bodyMedium
                  )
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = colors.accentCyan,
                  unfocusedBorderColor = colors.glassBorderStart.copy(alpha = 0.45f),
                  focusedTextColor = colors.textPrimary,
                  unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier.fillMaxWidth()
              )

              Spacer(modifier = Modifier.height(10.dp))

              Button(
                onClick = {
                  val finalName = customTagText.trim().ifBlank { presetDefaultLabel }
                  onSaveSnapshot(finalName, selectedPreset)
                  customTagText = ""
                },
                enabled = hasScannedPops,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                  containerColor = colors.accentCyan,
                  contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .height(48.dp)
                  .testTag("compare_save_snapshot_button")
              ) {
                Icon(
                  imageVector = Icons.Rounded.BookmarkAdd,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = stringResource(
                    if (hasScannedPops) R.string.compare_save_button else R.string.compare_no_scan_to_save
                  ),
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }
        }

        // 2. Saved Route Profiles List / Picker
        if (snapshots.isNotEmpty()) {
          item(key = "picker_header") {
            Text(
              text = stringResource(R.string.compare_saved_profiles, snapshots.size),
              style = MaterialTheme.typography.titleMedium,
              color = colors.textPrimary
            )
          }

          items(snapshots, key = { it.id }) { snap ->
            val isBase = snap.id == baselineId
            val isCand = snap.id == candidateId
            SavedProfileRow(
              snapshot = snap,
              isBaseline = isBase,
              isCandidate = isCand,
              isPersian = localeInfo.isPersian,
              usePersianDigits = usePersianDigits,
              formattedTime = NumberFormatter.formatTime(snap.createdAtMillis, localeInfo.locale, usePersianDigits),
              onPickBaseline = { baselineId = snap.id },
              onPickCandidate = { candidateId = snap.id },
              onDelete = { onDeleteSnapshot(snap.id) }
            )
          }
        } else {
          item(key = "empty_profiles") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
              Text(
                text = stringResource(R.string.compare_empty_state),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.padding(20.dp)
              )
            }
          }
        }

        // 3. Side-by-Side Comparison Summary & POP Deltas
        if (comparison != null) {
          item(key = "comparison_banner") {
            ComparisonWinnerCard(
              summary = comparison,
              usePersianDigits = usePersianDigits
            )
          }

          items(comparison.popDeltas.take(12), key = { "delta_${it.popId}" }) { delta ->
            PopDeltaRow(
              delta = delta,
              isPersian = localeInfo.isPersian,
              usePersianDigits = usePersianDigits
            )
          }
        } else if (snapshots.size == 1) {
          item(key = "need_second") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
              Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Icon(
                  imageVector = Icons.Rounded.CompareArrows,
                  contentDescription = null,
                  tint = colors.accentPurple
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                  text = stringResource(R.string.compare_need_two_profiles),
                  style = MaterialTheme.typography.bodyMedium,
                  color = colors.textSecondary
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

@Composable
private fun SavedProfileRow(
  snapshot: RouteSnapshot,
  isBaseline: Boolean,
  isCandidate: Boolean,
  isPersian: Boolean,
  usePersianDigits: Boolean,
  formattedTime: String,
  onPickBaseline: () -> Unit,
  onPickCandidate: () -> Unit,
  onDelete: () -> Unit
) {
  val colors = LocalRadarColors.current
  val bestTitle = if (isPersian) snapshot.bestPopTitleFa else snapshot.bestPopTitle

  GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = snapshot.tagName,
          style = MaterialTheme.typography.titleMedium,
          color = colors.textPrimary,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = "${snapshot.bestPopFlag} $bestTitle • ${
            snapshot.bestPingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--"
          } • $formattedTime",
          style = MaterialTheme.typography.labelMedium,
          color = colors.textSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        MeasurementTypePill(
          type = snapshot.measurementType,
          viaRelayPopId = null,
          isLegacy = snapshot.isLegacy
        )
      }

      Spacer(modifier = Modifier.width(6.dp))

      SlotPill(
        label = "A",
        selected = isBaseline,
        accent = colors.accentPurple,
        onClick = onPickBaseline
      )
      Spacer(modifier = Modifier.width(6.dp))
      SlotPill(
        label = "B",
        selected = isCandidate,
        accent = colors.accentCyan,
        onClick = onPickCandidate
      )
      IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
        Icon(
          imageVector = Icons.Rounded.DeleteOutline,
          contentDescription = null,
          tint = colors.textSecondary,
          modifier = Modifier.size(18.dp)
        )
      }
    }
  }
}

@Composable
private fun SlotPill(
  label: String,
  selected: Boolean,
  accent: Color,
  onClick: () -> Unit
) {
  val colors = LocalRadarColors.current
  Box(
    modifier = Modifier
      .clip(RoundedCornerShape(10.dp))
      .background(if (selected) accent.copy(alpha = 0.25f) else colors.glassSurfaceElevated)
      .border(
        width = 1.dp,
        color = if (selected) accent else colors.glassBorderStart.copy(alpha = 0.3f),
        shape = RoundedCornerShape(10.dp)
      )
      .clickable(onClick = onClick)
      .padding(horizontal = 10.dp, vertical = 6.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = if (selected) accent else colors.textSecondary,
      fontWeight = FontWeight.Bold
    )
  }
}

@Composable
private fun ComparisonWinnerCard(
  summary: com.example.core.model.RouteComparisonSummary,
  usePersianDigits: Boolean
) {
  val colors = LocalRadarColors.current
  val headline = when (summary.winner) {
    ComparisonWinner.CANDIDATE -> stringResource(
      R.string.compare_winner_faster,
      summary.candidate.tagName,
      NumberFormatter.formatInt(abs(summary.top5DeltaMs ?: summary.bestPingDeltaMs ?: 0), usePersianDigits)
    )
    ComparisonWinner.BASELINE -> stringResource(
      R.string.compare_winner_faster,
      summary.baseline.tagName,
      NumberFormatter.formatInt(abs(summary.top5DeltaMs ?: summary.bestPingDeltaMs ?: 0), usePersianDigits)
    )
    ComparisonWinner.TIE -> stringResource(R.string.compare_winner_tie)
    ComparisonWinner.INCOMPATIBLE -> stringResource(R.string.compare_winner_incompatible)
    ComparisonWinner.INSUFFICIENT_DATA -> stringResource(R.string.compare_winner_insufficient)
  }
  val glowColor = when (summary.winner) {
    ComparisonWinner.INCOMPATIBLE -> colors.accentOrange
    ComparisonWinner.INSUFFICIENT_DATA -> colors.accentPurple
    else -> colors.accentGreen
  }

  GlassCard(
    modifier = Modifier.fillMaxWidth(),
    glowColor = glowColor,
    elevated = true
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Text(
        text = "A: ${summary.baseline.tagName}  vs  B: ${summary.candidate.tagName}",
        style = MaterialTheme.typography.labelMedium,
        color = colors.accentCyan,
        fontWeight = FontWeight.Bold
      )
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = headline,
        style = MaterialTheme.typography.titleMedium,
        color = colors.textPrimary,
        fontWeight = FontWeight.Bold
      )
    }
  }
}

@Composable
private fun PopDeltaRow(
  delta: PopRouteDelta,
  isPersian: Boolean,
  usePersianDigits: Boolean
) {
  val colors = LocalRadarColors.current
  val title = if (isPersian) delta.titleFa else delta.titleEn
  val d = delta.pingDeltaMs
  val deltaColor = when {
    d == null -> colors.textSecondary
    d < 0 -> colors.accentGreen
    d > 0 -> colors.accentRed
    else -> colors.textSecondary
  }
  val deltaText = when {
    d == null -> "--"
    d < 0 -> "-${NumberFormatter.formatInt(abs(d), usePersianDigits)} ms"
    d > 0 -> "+${NumberFormatter.formatInt(d, usePersianDigits)} ms"
    else -> "0 ms"
  }

  GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(text = delta.flag, fontSize = 22.sp)
      Spacer(modifier = Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.bodyMedium,
          color = colors.textPrimary,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = "A: ${
            delta.baselinePingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--"
          }   •   B: ${
            delta.candidatePingMs?.let { "${NumberFormatter.formatInt(it, usePersianDigits)} ms" } ?: "--"
          }",
          style = MaterialTheme.typography.labelSmall,
          color = colors.textSecondary
        )
      }
      Text(
        text = deltaText,
        style = MaterialTheme.typography.labelLarge,
        color = deltaColor,
        fontWeight = FontWeight.Bold
      )
    }
  }
}
