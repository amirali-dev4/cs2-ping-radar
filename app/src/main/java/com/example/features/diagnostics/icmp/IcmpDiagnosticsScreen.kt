package com.example.features.diagnostics.icmp

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.model.SdrPop
import com.example.core.network.icmp.IcmpAttemptResult
import com.example.core.network.icmp.IcmpAttemptStatus
import com.example.core.network.icmp.IcmpDiagnosticPhase
import com.example.core.network.icmp.IcmpDiagnosticPhaseResult
import com.example.core.network.icmp.IcmpNetworkSnapshot
import com.example.core.network.icmp.IcmpPhaseStatus
import com.example.shared.CyberBackground
import com.example.shared.GlassCard
import com.example.shared.PredictiveBackScaleContainer
import com.example.ui.theme.LocalRadarColors
import java.util.Locale

@Composable
fun IcmpDiagnosticsScreen(
  pops: List<SdrPop>,
  viewModel: IcmpDiagnosticsViewModel,
  onBack: () -> Unit,
  modifier: Modifier = Modifier
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val colors = LocalRadarColors.current
  val context = LocalContext.current
  val clipboardManager = LocalClipboardManager.current

  PredictiveBackScaleContainer(
    enabled = true,
    onBack = onBack,
    modifier = modifier
  ) {
    CyberBackground(staticMesh = true, showParticles = false) {
      Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
      ) { innerPadding ->
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .statusBarsPadding()
            .navigationBarsPadding(),
          contentAlignment = Alignment.TopCenter
        ) {
          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            item(key = "header") {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
              ) {
                IconButton(
                  onClick = onBack,
                  modifier = Modifier.testTag("icmp_diag_back_button")
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = colors.textPrimary
                  )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.icmp_diag_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                  )
                  Spacer(modifier = Modifier.height(4.dp))
                  Box(
                    modifier = Modifier
                      .clip(RoundedCornerShape(50))
                      .background(colors.accentOrange.copy(alpha = 0.16f))
                      .border(1.dp, colors.accentOrange.copy(alpha = 0.55f), RoundedCornerShape(50))
                      .padding(horizontal = 10.dp, vertical = 3.dp)
                  ) {
                    Text(
                      text = stringResource(R.string.icmp_diag_badge),
                      style = MaterialTheme.typography.labelSmall,
                      color = colors.accentOrange,
                      fontWeight = FontWeight.Bold
                    )
                  }
                }
                RunStateBadge(runState = uiState.runState)
              }
            }

            item(key = "warning") {
              GlassCard(
                modifier = Modifier.fillMaxWidth(),
                glowColor = colors.accentOrange
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                  verticalAlignment = Alignment.Top,
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = colors.accentOrange,
                    modifier = Modifier.size(20.dp)
                  )
                  Text(
                    text = stringResource(R.string.icmp_diag_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                  )
                }
              }
            }

            item(key = "controls") {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                  Button(
                    onClick = { viewModel.startDiagnostic(pops) },
                    enabled = !uiState.isRunning,
                    modifier = Modifier
                      .weight(1f)
                      .height(48.dp)
                      .testTag("icmp_diag_run_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                      containerColor = colors.accentCyan,
                      contentColor = if (colors.isDark) Color(0xFF00141A) else Color.White
                    )
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.PlayArrow,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                      text = stringResource(R.string.icmp_diag_run),
                      fontWeight = FontWeight.Bold
                    )
                  }

                  OutlinedButton(
                    onClick = viewModel::stopDiagnostic,
                    enabled = uiState.isRunning,
                    modifier = Modifier
                      .height(48.dp)
                      .testTag("icmp_diag_stop_button"),
                    shape = RoundedCornerShape(14.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.Stop,
                      contentDescription = null,
                      tint = if (uiState.isRunning) colors.accentRed else colors.textSecondary,
                      modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = stringResource(R.string.icmp_diag_stop),
                      color = if (uiState.isRunning) colors.accentRed else colors.textSecondary
                    )
                  }
                }

                if (uiState.isRunning) {
                  LinearProgressIndicator(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(50)),
                    color = colors.accentCyan,
                    trackColor = colors.glassSurfaceElevated
                  )
                }

                uiState.scanId?.let { scanId ->
                  Text(
                    text = stringResource(R.string.icmp_diag_scan_id, scanId),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    fontFamily = FontFamily.Monospace
                  )
                }
              }
            }

            uiState.networkSnapshot?.let { snapshot ->
              item(key = "network_snapshot") {
                NetworkSnapshotCard(
                  snapshot = snapshot,
                  networkChangedDuringRun = uiState.networkChangedDuringRun
                )
              }
            }

            if (uiState.phases.isEmpty()) {
              item(key = "empty_hint") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                  Column(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.Science,
                      contentDescription = null,
                      tint = colors.accentCyan,
                      modifier = Modifier.size(32.dp)
                    )
                    Text(
                      text = stringResource(R.string.icmp_diag_empty_hint),
                      style = MaterialTheme.typography.bodyMedium,
                      color = colors.textSecondary
                    )
                  }
                }
              }
            } else {
              items(
                items = uiState.phases,
                key = { it.phase.name }
              ) { phase ->
                PhaseResultCard(phase = phase)
              }
            }

            uiState.errorMessage?.let { msg ->
              item(key = "error_message") {
                GlassCard(modifier = Modifier.fillMaxWidth(), glowColor = colors.accentRed) {
                  Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.accentRed,
                    modifier = Modifier.padding(14.dp)
                  )
                }
              }
            }

            uiState.report?.let { report ->
              item(key = "copy_report") {
                Button(
                  onClick = {
                    val text = report.toCopyableText()
                    clipboardManager.setText(AnnotatedString(text))
                    Toast.makeText(
                      context,
                      context.getString(R.string.icmp_diag_report_copied),
                      Toast.LENGTH_SHORT
                    ).show()
                  },
                  modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("icmp_diag_copy_report_button"),
                  shape = RoundedCornerShape(14.dp),
                  colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPurple,
                    contentColor = Color.White
                  )
                ) {
                  Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = stringResource(R.string.icmp_diag_copy_report),
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }

            item(key = "bottom_spacer") {
              Spacer(modifier = Modifier.height(24.dp))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun RunStateBadge(runState: IcmpDiagnosticRunState) {
  val colors = LocalRadarColors.current
  val (labelRes, color) = when (runState) {
    IcmpDiagnosticRunState.IDLE -> R.string.icmp_diag_state_idle to colors.textSecondary
    IcmpDiagnosticRunState.RUNNING -> R.string.icmp_diag_state_running to colors.accentCyan
    IcmpDiagnosticRunState.COMPLETED -> R.string.icmp_diag_state_completed to colors.accentGreen
    IcmpDiagnosticRunState.FAILED -> R.string.icmp_diag_state_failed to colors.accentRed
    IcmpDiagnosticRunState.CANCELLED -> R.string.icmp_diag_state_cancelled to colors.accentOrange
  }
  Box(
    modifier = Modifier
      .clip(RoundedCornerShape(50))
      .background(color.copy(alpha = 0.16f))
      .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(50))
      .padding(horizontal = 10.dp, vertical = 5.dp)
  ) {
    Text(
      text = stringResource(labelRes),
      style = MaterialTheme.typography.labelSmall,
      color = color,
      fontWeight = FontWeight.SemiBold
    )
  }
}

@Composable
private fun NetworkSnapshotCard(
  snapshot: IcmpNetworkSnapshot,
  networkChangedDuringRun: Boolean
) {
  val colors = LocalRadarColors.current
  val yes = stringResource(R.string.icmp_diag_cap_yes)
  val no = stringResource(R.string.icmp_diag_cap_no)

  GlassCard(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Text(
        text = stringResource(R.string.icmp_diag_network_title),
        style = MaterialTheme.typography.titleSmall,
        color = colors.accentCyan,
        fontWeight = FontWeight.Bold
      )
      if (!snapshot.hasActiveNetwork) {
        Text(
          text = stringResource(R.string.icmp_diag_network_none),
          style = MaterialTheme.typography.bodySmall,
          color = colors.accentOrange
        )
      } else {
        Text(
          text = stringResource(
            R.string.icmp_diag_network_transports,
            snapshot.transports.ifEmpty { listOf("UNKNOWN") }.joinToString(", ")
          ),
          style = MaterialTheme.typography.bodySmall,
          color = colors.textPrimary,
          fontFamily = FontFamily.Monospace
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Text(
            text = stringResource(R.string.icmp_diag_cap_internet, if (snapshot.hasInternetCapability) yes else no),
            style = MaterialTheme.typography.labelSmall,
            color = if (snapshot.hasInternetCapability) colors.accentGreen else colors.accentOrange
          )
          Text(
            text = stringResource(R.string.icmp_diag_cap_validated, if (snapshot.isValidated) yes else no),
            style = MaterialTheme.typography.labelSmall,
            color = if (snapshot.isValidated) colors.accentGreen else colors.accentOrange
          )
          Text(
            text = stringResource(R.string.icmp_diag_cap_vpn, if (snapshot.isVpn) yes else no),
            style = MaterialTheme.typography.labelSmall,
            color = if (snapshot.isVpn) colors.accentPurple else colors.textSecondary
          )
        }
        if (snapshot.hasInternetCapability && !snapshot.isValidated) {
          Text(
            text = stringResource(R.string.icmp_diag_unvalidated_note),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accentOrange
          )
        }
        if (snapshot.isVpn) {
          Text(
            text = stringResource(R.string.icmp_diag_vpn_note),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary
          )
        }
      }
      if (networkChangedDuringRun) {
        Text(
          text = stringResource(R.string.icmp_diag_network_changed_banner),
          style = MaterialTheme.typography.bodySmall,
          color = colors.accentRed,
          fontWeight = FontWeight.SemiBold
        )
      }
    }
  }
}

@Composable
private fun PhaseResultCard(phase: IcmpDiagnosticPhaseResult) {
  val colors = LocalRadarColors.current
  val titleRes = when (phase.phase) {
    IcmpDiagnosticPhase.LOOPBACK -> R.string.icmp_diag_phase_loopback
    IcmpDiagnosticPhase.EXTERNAL_CONTROL -> R.string.icmp_diag_phase_external
    IcmpDiagnosticPhase.VALVE_RELAY -> R.string.icmp_diag_phase_valve_relay
  }
  val (statusLabelRes, statusColor) = when (phase.status) {
    IcmpPhaseStatus.PENDING -> R.string.icmp_status_pending to colors.textSecondary
    IcmpPhaseStatus.RUNNING -> R.string.icmp_status_running to colors.accentCyan
    IcmpPhaseStatus.RESPONDED -> R.string.icmp_status_responded to colors.accentGreen
    IcmpPhaseStatus.NO_ECHO_REPLY -> R.string.icmp_status_no_echo_reply to colors.accentOrange
    IcmpPhaseStatus.SKIPPED_NO_INTERNET -> R.string.icmp_status_skipped_no_internet to colors.textSecondary
    IcmpPhaseStatus.NO_ELIGIBLE_TARGET -> R.string.icmp_status_no_eligible_target to colors.accentOrange
    IcmpPhaseStatus.INVALID_TARGET -> R.string.icmp_status_invalid_target to colors.accentRed
    IcmpPhaseStatus.SOCKET_UNAVAILABLE -> R.string.icmp_status_socket_unavailable to colors.accentRed
    IcmpPhaseStatus.SOCKET_ERROR -> R.string.icmp_status_socket_error to colors.accentRed
    IcmpPhaseStatus.NETWORK_CHANGED -> R.string.icmp_status_network_changed to colors.accentOrange
    IcmpPhaseStatus.CANCELLED -> R.string.icmp_status_cancelled to colors.textSecondary
  }

  GlassCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("icmp_diag_phase_${phase.phase.name.lowercase(Locale.US)}")
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = stringResource(titleRes),
          style = MaterialTheme.typography.titleSmall,
          color = colors.textPrimary,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f)
        )
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(statusColor.copy(alpha = 0.16f))
            .border(1.dp, statusColor.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
          Text(
            text = stringResource(statusLabelRes),
            style = MaterialTheme.typography.labelSmall,
            color = statusColor,
            fontWeight = FontWeight.SemiBold
          )
        }
      }

      val targetText = phase.targetIp?.let { ip ->
        val meta = if (phase.popId != null) " (${phase.popId}:${phase.relayPort ?: 27015})" else ""
        stringResource(R.string.icmp_diag_phase_target, "$ip$meta")
      } ?: stringResource(R.string.icmp_diag_phase_no_target)

      Text(
        text = targetText,
        style = MaterialTheme.typography.bodySmall,
        color = colors.textSecondary,
        fontFamily = FontFamily.Monospace
      )

      if (phase.status == IcmpPhaseStatus.NO_ECHO_REPLY) {
        Text(
          text = stringResource(R.string.icmp_diag_no_reply_note),
          style = MaterialTheme.typography.labelSmall,
          color = colors.accentOrange
        )
      }

      val summary = phase.summary
      if (phase.attempts.isNotEmpty()) {
        Text(
          text = stringResource(
            R.string.icmp_diag_phase_stats,
            summary.validReplies.toString(),
            summary.attemptsSent.toString(),
            summary.timeoutCount.toString(),
            summary.errorCount.toString()
          ),
          style = MaterialTheme.typography.labelSmall,
          color = colors.textPrimary
        )

        if (summary.validReplies > 0) {
          Text(
            text = stringResource(
              R.string.icmp_diag_phase_rtt,
              formatMsOrDash(summary.minRttMs),
              formatMsOrDash(summary.avgRttMs),
              formatMsOrDash(summary.medianRttMs),
              formatMsOrDash(summary.maxRttMs),
              formatMsOrDash(summary.adjacentJitterMs)
            ),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accentCyan,
            fontFamily = FontFamily.Monospace
          )
        }

        val firstError = phase.attempts.firstOrNull { it.failingOperation != null || it.errno != null }
        if (firstError != null) {
          Text(
            text = stringResource(
              R.string.icmp_diag_phase_failure,
              firstError.failingOperation ?: "unknown",
              firstError.errno?.toString() ?: "—",
              firstError.errnoName ?: ""
            ),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accentRed,
            fontFamily = FontFamily.Monospace
          )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = stringResource(R.string.icmp_diag_attempts_title, phase.attempts.size.toString()),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary
          )
          phase.attempts.forEach { attempt ->
            AttemptRow(attempt)
          }
        }
      }
    }
  }
}

@Composable
private fun AttemptRow(attempt: IcmpAttemptResult) {
  val colors = LocalRadarColors.current
  val statusColor = when (attempt.status) {
    IcmpAttemptStatus.RESPONDED -> colors.accentGreen
    IcmpAttemptStatus.TIMEOUT -> colors.accentOrange
    IcmpAttemptStatus.SOCKET_UNAVAILABLE, IcmpAttemptStatus.SOCKET_ERROR -> colors.accentRed
    IcmpAttemptStatus.NETWORK_CHANGED, IcmpAttemptStatus.CANCELLED -> colors.textSecondary
  }
  val rttLabel = attempt.rttMs?.let { String.format(Locale.US, "%.2f ms", it) } ?: "—"
  val errSuffix = if (attempt.errno != null || attempt.errnoName != null) {
    " • ${attempt.failingOperation ?: "err"}:${attempt.errnoName ?: attempt.errno}"
  } else {
    ""
  }
  val ignoredSuffix = if (attempt.ignoredPackets > 0) " • ign:${attempt.ignoredPackets}" else ""

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Text(
      text = "#${attempt.sequence} ${attempt.status.name}$errSuffix$ignoredSuffix",
      style = MaterialTheme.typography.labelSmall,
      color = statusColor,
      fontFamily = FontFamily.Monospace,
      modifier = Modifier.weight(1f)
    )
    Text(
      text = rttLabel,
      style = MaterialTheme.typography.labelSmall,
      color = colors.textPrimary,
      fontFamily = FontFamily.Monospace
    )
  }
}

private fun formatMsOrDash(value: Double?): String =
  value?.let { String.format(Locale.US, "%.1fms", it) } ?: "—"
