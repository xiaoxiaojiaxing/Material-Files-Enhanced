package me.zhanghai.android.files.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class RemoteAudioReadBufferTest {
    @Test
    fun startupTargetAdaptsToDurationAndEstimatedByteRate() {
        assertEquals(375_000L, remoteStartupTargetUs(480_000, 30_000_000))
        assertEquals(750_000L, remoteStartupTargetUs(960_000, 60_000_000))
        assertEquals(1_000_000L, remoteStartupTargetUs(1_920_000, 120_000_000))
        assertEquals(300_000L, remoteStartupTargetUs(64_000, 4_000_000))
        assertEquals(1_000_000L, remoteStartupTargetUs(34_560_000, 180_000_000))
        assertEquals(1_000_000L, remoteStartupTargetUs(Long.MAX_VALUE, 300_000_000))
        assertEquals(1_000_000L, remoteStartupTargetUs(-1, 60_000_000))
        assertEquals(1_000_000L, remoteStartupTargetUs(960_000, Long.MIN_VALUE + 1))
    }

    @Test
    fun shortWebDavReadDoesNotApplyToLosslessOrUnknownFiles() {
        assertEquals(true, hasShortWebDavAudioRead("track.MP3"))
        assertEquals(false, hasShortWebDavAudioRead("track.wav"))
        assertEquals(false, hasShortWebDavAudioRead("track.flac"))
        assertEquals(false, hasShortWebDavAudioRead(null))
    }

    @Test
    fun hugeFileUsesOnlyOneBoundedWindow() {
        val inputLength = 5L * 1024 * 1024 * 1024
        val window = RemoteAudioReadBuffer(32)
        window.reset(inputLength)
        val output = ByteArray(40)
        var upstreamBuffer: ByteArray? = null
        var fetches = 0
        repeat(4) {
            assertEquals(32, window.read(output, 4, 36) { data, count ->
                assertEquals(32, count)
                assertEquals(32, data.size)
                upstreamBuffer?.let { previous -> assertSame(previous, data) }
                upstreamBuffer = data
                data.fill((++fetches).toByte())
                count
            })
            assertArrayEquals(ByteArray(32) { fetches.toByte() }, output.copyOfRange(4, 36))
            assertEquals(0, output[3].toInt())
            assertEquals(0, output[36].toInt())
        }
        assertEquals(4, fetches)
    }

    @Test
    fun backwardAndForwardSeeksDiscardPreviousWindowAndClampTheTail() {
        val window = RemoteAudioReadBuffer(8)
        val data = ByteArray(4)
        val fileSize = 5_000_000_000L
        for (start in listOf(fileSize - 2, 0L, fileSize - 3)) {
            window.reset(fileSize - start)
            val available = minOf(fileSize - start, 4).toInt()
            val result = window.read(data, 0, data.size) { bytes, count ->
                assertEquals(minOf(fileSize - start, 8).toInt(), count)
                repeat(count) { bytes[it] = (start + it).toByte() }
                count
            }
            assertEquals(available, result)
            assertArrayEquals(ByteArray(available) { (start + it).toByte() }, data.copyOf(available))
        }
        assertEquals(-1, window.read(data, 0, data.size) { _, _ -> error("Read at EOF") })
    }

    @Test
    fun shortReadsAreConsumedWithoutDiscardingBytes() {
        val window = RemoteAudioReadBuffer(8)
        window.reset(5)
        val output = ByteArray(5)
        var position = 0
        val upstream = { data: ByteArray, count: Int ->
            minOf(count, 2).also { n -> repeat(n) { data[it] = (++position).toByte() } }
        }
        assertEquals(1, window.read(output, 0, 1, upstream))
        assertEquals(1, window.read(output, 1, 4, upstream))
        assertEquals(2, window.read(output, 2, 3, upstream))
        assertEquals(1, window.read(output, 4, 1, upstream))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), output)
        assertEquals(-1, window.read(output, 0, 1, upstream))
    }

    @Test
    fun failureDoesNotPublishPartiallyFilledWindow() {
        val window = RemoteAudioReadBuffer(8)
        val data = ByteArray(3)
        window.reset(3)
        assertThrows(IOException::class.java) {
            window.read(data, 0, 3) { bytes, _ ->
                bytes[0] = 100.toByte()
                throw IOException("Simulated temporary failure")
            }
        }
        assertArrayEquals(ByteArray(3), data)
        assertEquals(3, window.read(data, 0, 3) { bytes, count -> bytes.fill(11); count })
        assertArrayEquals(byteArrayOf(11, 11, 11), data)
    }

    @Test
    fun unknownLengthEndsNormallyButKnownTruncationFails() {
        val window = RemoteAudioReadBuffer(8)
        val data = ByteArray(4)
        window.reset(-1)
        assertEquals(-1, window.read(data, 0, 4) { _, _ -> -1 })
        assertEquals(-1, window.read(data, 0, 4) { _, _ -> error("Repeated upstream EOF") })
        window.reset(4)
        assertThrows(EOFException::class.java) { window.read(data, 0, 4) { _, _ -> -1 } }
        assertThrows(IOException::class.java) { window.read(data, 0, 4) { _, _ -> 0 } }
        assertThrows(IOException::class.java) { window.read(data, 0, 4) { _, count -> count + 1 } }
    }

    @Test
    fun closeIsIdempotentAndReopeningDoesNotReuseOldBytes() {
        val window = RemoteAudioReadBuffer(8)
        val data = ByteArray(4)
        window.reset(8)
        lateinit var oldBuffer: ByteArray
        assertEquals(4, window.read(data, 0, 4) { buffer, count -> oldBuffer = buffer; count })
        window.close()
        window.close()
        assertEquals(0, window.read(data, 4, 0) { _, _ -> error("Empty read") })
        assertEquals(-1, window.read(data, 0, 4) { _, _ -> error("Closed read") })
        window.reset(4)
        assertEquals(4, window.read(data, 0, 4) { buffer, count ->
            assertNotSame(oldBuffer, buffer)
            buffer.fill(7)
            count
        })
        assertArrayEquals(byteArrayOf(7, 7, 7, 7), data)
    }
}
