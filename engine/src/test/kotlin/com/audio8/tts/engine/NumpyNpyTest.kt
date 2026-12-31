package com.audio8.tts.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

class NumpyNpyTest {
    private fun npy(descr: String, shape: IntArray, fortran: Boolean, data: ByteArray): ByteArray {
        val header = "{'descr': '$descr', 'fortran_order': ${if (fortran) "True" else "False"}, " +
            "'shape': (${shape.joinToString(", ")}${if (shape.size == 1) "," else ""}), }"
        val prefix = 10
        var pad = 16 - ((prefix + header.length + 1) % 16)
        if (pad == 16) pad = 0
        val headerBytes = (header + " ".repeat(pad) + "\n").toByteArray(Charsets.ISO_8859_1)
        val out = ByteArray(prefix + headerBytes.size + data.size)
        val magic = byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte(), 1, 0)
        System.arraycopy(magic, 0, out, 0, magic.size)
        out[8] = (headerBytes.size and 0xff).toByte()
        out[9] = ((headerBytes.size ushr 8) and 0xff).toByte()
        System.arraycopy(headerBytes, 0, out, prefix, headerBytes.size)
        System.arraycopy(data, 0, out, prefix + headerBytes.size, data.size)
        return out
    }

    @Test
    fun readsLittleEndianInt64CodesLikeNumpy() {
        val values = longArrayOf(3499, 621, 2013, 0, 4095, 0x123456789L)
        val buf = ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) buf.putLong(v)
        val arr = Npy.parse(npy("<i8", intArrayOf(2, 3), false, buf.array()))
        assertEquals(listOf(2, 3), arr.shape.toList())
        assertEquals(values[0], arr.get(intArrayOf(0, 0)))
        assertEquals(values[1], arr.get(intArrayOf(0, 1)))
        assertEquals(values[2], arr.get(intArrayOf(0, 2)))
        assertEquals(values[3], arr.get(intArrayOf(1, 0)))
        assertEquals(values[4], arr.get(intArrayOf(1, 1)))
        assertEquals(values[5], arr.get(intArrayOf(1, 2)))
    }

    @Test
    fun readsBigEndianAndSignedValues() {
        val big = ByteBuffer.allocate(4 * 8).order(ByteOrder.BIG_ENDIAN)
        big.putLong(42L).putLong(-7L).putLong(Long.MAX_VALUE).putLong(Long.MIN_VALUE)
        val arr = Npy.parse(npy(">i8", intArrayOf(2, 2), false, big.array()))
        assertEquals(42L, arr.get(intArrayOf(0, 0)))
        assertEquals(-7L, arr.get(intArrayOf(0, 1)))
        assertEquals(Long.MAX_VALUE, arr.get(intArrayOf(1, 0)))
        assertEquals(Long.MIN_VALUE, arr.get(intArrayOf(1, 1)))

        val i16 = ByteBuffer.allocate(3 * 2).order(ByteOrder.LITTLE_ENDIAN)
        i16.putShort(-2).putShort(3499).putShort(Short.MAX_VALUE)
        val a16 = Npy.parse(npy("<i2", intArrayOf(3), false, i16.array()))
        assertEquals(-2L, a16.get(intArrayOf(0)))
        assertEquals(3499L, a16.get(intArrayOf(1)))
        assertEquals(32767L, a16.get(intArrayOf(2)))
    }

    @Test
    fun readsUnsignedAndFortranOrder() {
        val u2 = ByteBuffer.allocate(4 * 2).order(ByteOrder.LITTLE_ENDIAN)
        u2.putShort(65535.toShort()).putShort(0).putShort(1).putShort(4095)
        val a2 = Npy.parse(npy("<u2", intArrayOf(2, 2), false, u2.array()))
        assertEquals(65535L, a2.get(intArrayOf(0, 0)))
        assertEquals(4095L, a2.get(intArrayOf(1, 1)))

        // Fortran order: column-major storage of [[1, 2, 3], [4, 5, 6]] is 1,4,2,5,3,6.
        val f = ByteBuffer.allocate(6 * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (v in longArrayOf(1, 4, 2, 5, 3, 6)) f.putLong(v)
        val af = Npy.parse(npy("<i8", intArrayOf(2, 3), true, f.array()))
        assertEquals(1L, af.get(intArrayOf(0, 0)))
        assertEquals(2L, af.get(intArrayOf(0, 1)))
        assertEquals(3L, af.get(intArrayOf(0, 2)))
        assertEquals(4L, af.get(intArrayOf(1, 0)))
        assertEquals(5L, af.get(intArrayOf(1, 1)))
        assertEquals(6L, af.get(intArrayOf(1, 2)))
    }

    @Test
    fun bundledReferenceCodesMatchNumpyValues() {
        val path = listOf(
            Path.of("../app/src/main/assets/models/0.1B/reference_codes.npy"),
            Path.of(".research/models/0.1B/reference_codes.npy"),
        ).map { it.toAbsolutePath().normalize() }.firstOrNull { Files.isRegularFile(it) }
        assumeTrue("reference_codes.npy not found", path != null)
        val arr = Npy.load(path!!)
        assertEquals(listOf(10, 110), arr.shape.toList())
        // Row 0 starts with 3499, 621, 2013; all values must be valid codec codes.
        assertEquals(3499L, arr.get(intArrayOf(0, 0)))
        assertEquals(621L, arr.get(intArrayOf(0, 1)))
        assertEquals(2013L, arr.get(intArrayOf(0, 2)))
        assertTrue(arr.data.all { it in 0L..4095L })
    }
}
