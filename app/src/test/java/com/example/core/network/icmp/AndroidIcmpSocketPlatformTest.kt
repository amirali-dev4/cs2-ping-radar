package com.example.core.network.icmp

import android.system.ErrnoException
import android.system.OsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidIcmpSocketPlatformTest {

  private val platform = AndroidIcmpSocketPlatform()

  @Test
  fun `sendTo translates plain SocketException without inventing errno`() {
    val root = SocketException("Network send aborted by OS")

    val thrown = runCatching {
      platform.executeSend { throw root }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("sendto", ex.operation)
    assertNull(ex.errno)
    assertNull(ex.errnoName)
    assertEquals("Network send aborted by OS", ex.message)
    assertEquals(root, ex.cause)
    assertFalse(ex.isUnavailable)
  }

  @Test
  fun `sendTo translates SocketException wrapping ErrnoException preserving real errno`() {
    val errnoCause = ErrnoException("sendto", OsConstants.EACCES)
    val root = SocketException("Socket send denied").apply { initCause(errnoCause) }

    val thrown = runCatching {
      platform.executeSend { throw root }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("sendto", ex.operation)
    assertEquals(OsConstants.EACCES, ex.errno)
    assertEquals("EACCES", ex.errnoName)
    assertEquals("Socket send denied", ex.message)
    assertEquals(root, ex.cause)
    assertTrue(ex.isUnavailable)
  }

  @Test
  fun `recvfrom translates plain SocketException without inventing errno or returning null`() {
    val root = SocketException("Socket closed during receive")

    val thrown = runCatching {
      platform.executeReceive { throw root }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("recvfrom", ex.operation)
    assertNull(ex.errno)
    assertNull(ex.errnoName)
    assertEquals("Socket closed during receive", ex.message)
    assertEquals(root, ex.cause)
    assertFalse(ex.isUnavailable)
  }

  @Test
  fun `recvfrom translates SocketException wrapping ErrnoException preserving real errno`() {
    val errnoCause = ErrnoException("recvfrom", OsConstants.ECONNRESET)
    val root = SocketException("Connection reset").apply { initCause(errnoCause) }

    val thrown = runCatching {
      platform.executeReceive { throw root }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("recvfrom", ex.operation)
    assertEquals(OsConstants.ECONNRESET, ex.errno)
    assertEquals("ECONNRESET", ex.errnoName)
    assertEquals("Connection reset", ex.message)
    assertEquals(root, ex.cause)
    assertFalse(ex.isUnavailable)
  }

  @Test
  fun `recvfrom keeps returning null on EAGAIN and EINTR ErrnoException`() {
    val eagainResult = platform.executeReceive {
      throw ErrnoException("recvfrom", OsConstants.EAGAIN)
    }
    val eintrResult = platform.executeReceive {
      throw ErrnoException("recvfrom", OsConstants.EINTR)
    }

    assertNull(eagainResult)
    assertNull(eintrResult)
  }

  @Test
  fun `sendTo preserves existing ErrnoException mapping including unavailability`() {
    val errnoError = ErrnoException("sendto", OsConstants.EPERM)

    val thrown = runCatching {
      platform.executeSend { throw errnoError }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("sendto", ex.operation)
    assertEquals(OsConstants.EPERM, ex.errno)
    assertEquals("EPERM", ex.errnoName)
    assertEquals(errnoError, ex.cause)
    assertTrue(ex.isUnavailable)
  }

  @Test
  fun `recvfrom preserves existing non-retryable ErrnoException mapping`() {
    val errnoError = ErrnoException("recvfrom", OsConstants.EBADF)

    val thrown = runCatching {
      platform.executeReceive { throw errnoError }
    }.exceptionOrNull()

    assertTrue(thrown is IcmpPlatformException)
    val ex = thrown as IcmpPlatformException
    assertEquals("recvfrom", ex.operation)
    assertEquals(OsConstants.EBADF, ex.errno)
    assertEquals("EBADF", ex.errnoName)
    assertEquals(errnoError, ex.cause)
    assertFalse(ex.isUnavailable)
  }
}
