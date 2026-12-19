package com.example.core.network.icmp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class IcmpEchoPacketCodecTest {

  @Test
  fun `buildEchoRequest writes ICMP header at offset zero with zeroed id and checksum plus sequence and nonce`() {
    val nonce = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0xBC.toByte(), 0xDE.toByte(), 0xF0.toByte())

    val packet = IcmpEchoPacketCodec.buildEchoRequest(sequence = 0x0102, nonce = nonce)

    assertEquals(IcmpEchoPacketCodec.HEADER_SIZE_BYTES + nonce.size, packet.size)
    // Byte 0: type ECHO_REQUEST (8), Byte 1: code 0
    assertEquals(IcmpEchoPacketCodec.TYPE_ECHO_REQUEST, packet[0].toInt() and 0xFF)
    assertEquals(0, packet[1].toInt() and 0xFF)
    // Bytes 2..3: checksum left zero for kernel ping-socket calculation
    assertEquals(0, packet[2].toInt() and 0xFF)
    assertEquals(0, packet[3].toInt() and 0xFF)
    // Bytes 4..5: identifier left zero (kernel owns ping-socket identifier)
    assertEquals(0, packet[4].toInt() and 0xFF)
    assertEquals(0, packet[5].toInt() and 0xFF)
    // Bytes 6..7: big-endian 16-bit sequence number
    assertEquals(0x01, packet[6].toInt() and 0xFF)
    assertEquals(0x02, packet[7].toInt() and 0xFF)
    // Bytes 8..end: payload nonce
    assertArrayEquals(nonce, packet.copyOfRange(8, packet.size))
  }

  @Test
  fun `parseEchoReply accepts valid reply starting at byte offset zero regardless of kernel-assigned identifier and checksum`() {
    val nonce = byteArrayOf(0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x22)
    val packet = byteArrayOf(
      0x00, // type: ECHO_REPLY (0)
      0x00, // code: 0
      0xAB.toByte(), 0xCD.toByte(), // checksum (kernel-managed)
      0x4D, 0x21, // identifier (kernel-rewritten to local ephemeral port)
      0x00, 0x07  // sequence: 7
    ) + nonce

    val parsed = IcmpEchoPacketCodec.parseEchoReply(
      packet = packet,
      expectedSequence = 7,
      expectedNonce = nonce
    )

    assertNotNull(parsed)
    assertEquals(IcmpEchoPacketCodec.TYPE_ECHO_REPLY, parsed?.type)
    assertEquals(0, parsed?.code)
    assertEquals(7, parsed?.sequence)
    assertEquals(0x4D21, parsed?.kernelIdentifier)
  }

  @Test
  fun `parseEchoReply rejects packets that prepend an IPv4 header`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val fakeIpv4Header = ByteArray(20) { if (it == 0) 0x45 else 0x00 }
    val icmpReply = byteArrayOf(0, 0, 0, 0, 0x12, 0x34, 0x00, 0x03) + nonce
    val withIpv4Header = fakeIpv4Header + icmpReply

    val parsed = IcmpEchoPacketCodec.parseEchoReply(
      packet = withIpv4Header,
      expectedSequence = 3,
      expectedNonce = nonce
    )

    assertNull(parsed)
  }

  @Test
  fun `parseEchoReply rejects truncated packet`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val truncatedHeader = byteArrayOf(0, 0, 0, 0, 0, 1, 0)
    val truncatedPayload = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 1, 1, 2, 3)

    assertNull(IcmpEchoPacketCodec.parseEchoReply(truncatedHeader, expectedSequence = 1, expectedNonce = nonce))
    assertNull(IcmpEchoPacketCodec.parseEchoReply(truncatedPayload, expectedSequence = 1, expectedNonce = nonce))
  }

  @Test
  fun `parseEchoReply rejects non-reply ICMP type`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val echoRequest = byteArrayOf(8, 0, 0, 0, 0, 1, 0, 1) + nonce
    val destUnreachable = byteArrayOf(3, 0, 0, 0, 0, 1, 0, 1) + nonce

    assertNull(IcmpEchoPacketCodec.parseEchoReply(echoRequest, expectedSequence = 1, expectedNonce = nonce))
    assertNull(IcmpEchoPacketCodec.parseEchoReply(destUnreachable, expectedSequence = 1, expectedNonce = nonce))
  }

  @Test
  fun `parseEchoReply rejects non-zero code`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val packet = byteArrayOf(0, 1, 0, 0, 0, 1, 0, 1) + nonce

    assertNull(IcmpEchoPacketCodec.parseEchoReply(packet, expectedSequence = 1, expectedNonce = nonce))
  }

  @Test
  fun `parseEchoReply rejects mismatched sequence number`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val packet = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 2) + nonce

    assertNull(IcmpEchoPacketCodec.parseEchoReply(packet, expectedSequence = 1, expectedNonce = nonce))
  }

  @Test
  fun `parseEchoReply rejects mismatched nonce`() {
    val expectedNonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val wrongNonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 9)
    val packet = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 5) + wrongNonce

    assertNull(IcmpEchoPacketCodec.parseEchoReply(packet, expectedSequence = 5, expectedNonce = expectedNonce))
  }

  @Test(expected = IllegalArgumentException::class)
  fun `buildEchoRequest rejects empty nonce`() {
    IcmpEchoPacketCodec.buildEchoRequest(sequence = 1, nonce = ByteArray(0))
  }

  @Test
  fun `buildEchoRequest masks sequence to 16-bit unsigned range`() {
    val nonce = byteArrayOf(0x01, 0x02, 0x03, 0x04)
    val packet = IcmpEchoPacketCodec.buildEchoRequest(sequence = 0x10004, nonce = nonce)
    assertEquals(0x00, packet[6].toInt() and 0xFF)
    assertEquals(0x04, packet[7].toInt() and 0xFF)
    assertNotNull(IcmpEchoPacketCodec.parseEchoReply(
      packet = byteArrayOf(0, 0, 0, 0, 0x22, 0x33, 0x00, 0x04) + nonce,
      expectedSequence = 0x10004,
      expectedNonce = nonce
    ))
  }

  @Test
  fun `parseEchoReply rejects packet with trailing unexpected bytes beyond expected nonce`() {
    val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val packet = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 1) + nonce + byteArrayOf(0x7F)

    assertNull(IcmpEchoPacketCodec.parseEchoReply(packet, expectedSequence = 1, expectedNonce = nonce))
  }
}
