package com.example.core.network.icmp

import android.os.Build
import androidx.compose.runtime.Immutable
import com.example.BuildConfig
import java.util.Locale

enum class IcmpDiagnosticPhase {
  LOOPBACK,
  EXTERNAL_CONTROL,
  VALVE_RELAY
}

enum class IcmpPhaseStatus {
  PENDING,
  RUNNING,
  RESPONDED,
  NO_ECHO_REPLY,
  SKIPPED_NO_INTERNET,
  NO_ELIGIBLE_TARGET,
  INVALID_TARGET,
  SOCKET_UNAVAILABLE,
  SOCKET_ERROR,
  NETWORK_CHANGED,
  CANCELLED
}

/**
 * Non-identifying device and app metadata included in the Stage 0 diagnostic report.
 */
@Immutable
data class IcmpDeviceMetadata(
  val appVersionName: String,
  val appVersionCode: Int,
  val androidApiLevel: Int,
  val manufacturer: String,
  val model: String
) {
  companion object {
    fun current(): IcmpDeviceMetadata = IcmpDeviceMetadata(
      appVersionName = BuildConfig.VERSION_NAME,
      appVersionCode = BuildConfig.VERSION_CODE,
      androidApiLevel = Build.VERSION.SDK_INT,
      manufacturer = Build.MANUFACTURER.orEmpty(),
      model = Build.MODEL.orEmpty()
    )
  }
}

@Immutable
data class IcmpDiagnosticPhaseResult(
  val phase: IcmpDiagnosticPhase,
  val targetIp: String?,
  val status: IcmpPhaseStatus,
  val popId: String? = null,
  val relayPort: Int? = null,
  val attempts: List<IcmpAttemptResult> = emptyList(),
  val summary: IcmpTargetSummary = IcmpTargetSummary.fromAttempts(emptyList()),
  val note: String? = null
)

/**
 * Privacy-safe Stage 0 diagnostic report.
 * Includes app/device/network capability metadata, scan configuration, per-attempt results,
 * aggregate RTT statistics, and OS socket errors with errno details.
 */
@Immutable
data class IcmpDiagnosticReport(
  val scanId: String,
  val generatedAtEpochMs: Long,
  val deviceMetadata: IcmpDeviceMetadata,
  val networkSnapshot: IcmpNetworkSnapshot,
  val networkChangedDuringRun: Boolean,
  val pollSliceMs: Int,
  val attemptTimeoutMs: Long,
  val attemptSpacingMs: Long,
  val attemptsPerPhase: Int,
  val phases: List<IcmpDiagnosticPhaseResult>
) {
  fun toCopyableText(): String = buildString {
    appendLine("CS2 Ping Radar — Stage 0 ICMP Diagnostic Report")
    appendLine("scan_id: $scanId")
    appendLine("generated_at_epoch_ms: $generatedAtEpochMs")
    appendLine("app_version: ${deviceMetadata.appVersionName} (${deviceMetadata.appVersionCode})")
    appendLine("API: ${deviceMetadata.androidApiLevel}")
    appendLine("device: ${deviceMetadata.manufacturer} ${deviceMetadata.model}".trim())
    appendLine()
    appendLine("[network]")
    appendLine("active_network: ${networkSnapshot.hasActiveNetwork}")
    appendLine("transports: ${if (networkSnapshot.transports.isEmpty()) "NONE" else networkSnapshot.transports.joinToString(", ")}")
    appendLine("VPN: ${networkSnapshot.isVpn}")
    appendLine("INTERNET: ${networkSnapshot.hasInternetCapability}")
    appendLine("VALIDATED: ${networkSnapshot.isValidated}")
    appendLine("network_changed_during_run: $networkChangedDuringRun")
    appendLine()
    appendLine("[config]")
    appendLine("socket_mode: AF_INET + SOCK_DGRAM + IPPROTO_ICMP")
    appendLine("poll_slice_ms: $pollSliceMs")
    appendLine("attempt_timeout_ms: $attemptTimeoutMs")
    appendLine("attempt_spacing_ms: $attemptSpacingMs")
    appendLine("attempts_per_phase: $attemptsPerPhase")

    phases.forEach { phase ->
      appendLine()
      appendLine("[phase:${phase.phase.name}]")
      appendLine("status: ${phase.status.name}")
      appendLine("target_ipv4: ${phase.targetIp ?: "NONE"}")
      if (phase.popId != null) {
        val portSuffix = phase.relayPort?.let { ":$it" }.orEmpty()
        appendLine("valve_metadata: ${phase.popId}$portSuffix")
      }
      if (!phase.note.isNullOrBlank()) {
        appendLine("note: ${phase.note}")
      }
      val s = phase.summary
      appendLine("attempts_sent: ${s.attemptsSent}, valid_replies: ${s.validReplies}, timeouts: ${s.timeoutCount}, errors: ${s.errorCount}")
      appendLine(
        "rtt_ms: min=${formatMs(s.minRttMs)}, avg=${formatMs(s.avgRttMs)}, median=${formatMs(s.medianRttMs)}, max=${formatMs(s.maxRttMs)}, adjacent_jitter=${formatMs(s.adjacentJitterMs)}"
      )

      val firstError = phase.attempts.firstOrNull { it.failingOperation != null || it.errno != null }
      if (firstError != null) {
        appendLine(
          "failure: op=${firstError.failingOperation ?: "unknown"} errno=${firstError.errno ?: "none"} symbol=${firstError.errnoName ?: "none"} msg=${firstError.errorMessage ?: "none"}"
        )
      }

      phase.attempts.forEach { attempt ->
        val rttPart = attempt.rttMs?.let { String.format(Locale.US, "%.2fms", it) } ?: "null"
        val errPart = if (attempt.failingOperation != null || attempt.errno != null) {
          " op=${attempt.failingOperation ?: "-"} errno=${attempt.errno ?: "-"} symbol=${attempt.errnoName ?: "-"}"
        } else {
          ""
        }
        val ignoredPart = if (attempt.ignoredPackets > 0) " ignored=${attempt.ignoredPackets}" else ""
        val idPart = attempt.kernelIdentifier?.let { " kernel_id=0x${it.toString(16)}" }.orEmpty()
        appendLine("  seq=${attempt.sequence} status=${attempt.status.name} rtt=$rttPart$idPart$ignoredPart$errPart")
      }
    }
  }

  private fun formatMs(value: Double?): String =
    value?.let { String.format(Locale.US, "%.2f", it) } ?: "null"
}
