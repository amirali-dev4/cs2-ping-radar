package com.example.core.network.icmp

/**
 * Pure codec for ICMPv4 Echo Request / Reply payloads carried over Android/Linux
 * `SOCK_DGRAM/IPPROTO_ICMP` ping sockets.
 *
 * Kernel semantics honored:
 * - Received datagrams start at the ICMP header (byte offset 0); there is NO IPv4 header.
 * - The kernel owns the Echo Identifier (mapped to the socket's local port) and recomputes
 *   the outgoing ICMP checksum, so both fields are written as zero in requests and the
 *   identifier is NOT matched against a caller-selected constant on replies.
 * - Replies are matched by ICMP type (0), code (0), 16-bit sequence number, and the exact
 *   per-request payload nonce (sender IPv4 is checked by the socket client).
 */
object IcmpEchoPacketCodec {

  const val HEADER_SIZE_BYTES = 8
  const val TYPE_ECHO_REQUEST = 8
  const val TYPE_ECHO_REPLY = 0
  const val CODE_ZERO = 0
  const val DEFAULT_NONCE_BYTES = 16

  fun buildEchoRequest(sequence: Int, nonce: ByteArray): ByteArray {
    require(nonce.isNotEmpty()) { "ICMP Echo nonce must not be empty" }
    val seq16 = sequence and 0xFFFF
    val packet = ByteArray(HEADER_SIZE_BYTES + nonce.size)
    packet[0] = TYPE_ECHO_REQUEST.toByte()
    packet[1] = CODE_ZERO.toByte()
    // Bytes 2..3: checksum (computed by kernel for SOCK_DGRAM/IPPROTO_ICMP)
    packet[2] = 0
    packet[3] = 0
    // Bytes 4..5: identifier (overwritten by kernel with local ping-socket port)
    packet[4] = 0
    packet[5] = 0
    // Bytes 6..7: big-endian 16-bit sequence number
    packet[6] = ((seq16 ushr 8) and 0xFF).toByte()
    packet[7] = (seq16 and 0xFF).toByte()
    System.arraycopy(nonce, 0, packet, HEADER_SIZE_BYTES, nonce.size)
    return packet
  }

  fun parseEchoReply(
    packet: ByteArray,
    expectedSequence: Int,
    expectedNonce: ByteArray
  ): ParsedIcmpEchoReply? {
    if (expectedNonce.isEmpty()) return null
    val expectedLength = HEADER_SIZE_BYTES + expectedNonce.size
    if (packet.size != expectedLength) return null

    val type = packet[0].toInt() and 0xFF
    val code = packet[1].toInt() and 0xFF
    if (type != TYPE_ECHO_REPLY || code != CODE_ZERO) return null

    val kernelId = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
    val sequence = ((packet[6].toInt() and 0xFF) shl 8) or (packet[7].toInt() and 0xFF)
    if (sequence != (expectedSequence and 0xFFFF)) return null

    // Constant-time comparison of the per-request random nonce
    var diff = 0
    for (i in expectedNonce.indices) {
      diff = diff or ((packet[HEADER_SIZE_BYTES + i].toInt() and 0xFF) xor (expectedNonce[i].toInt() and 0xFF))
    }
    if (diff != 0) return null

    return ParsedIcmpEchoReply(
      type = type,
      code = code,
      kernelIdentifier = kernelId,
      sequence = sequence
    )
  }
}
