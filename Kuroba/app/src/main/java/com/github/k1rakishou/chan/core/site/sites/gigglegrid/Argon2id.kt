package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Argon2id (version 0x13) with one lane, see https://www.rfc-editor.org/rfc/rfc9106. Only for [GigglegridPow], the
 * libraries that have it are many times bigger than everything else that is needed for the site.
 *
 * Not thread safe, the memory is used again for the next hash.
 * */
internal class Argon2id(
  private val salt: ByteArray,
  private val iterations: Int,
  private val memoryKib: Int
) {
  private val segmentLength = memoryKib / SLICES
  private val laneLength = segmentLength * SLICES
  private val memory = LongArray(laneLength * BLOCK_SIZE)

  private val block = LongArray(BLOCK_SIZE)
  private val addressInput = LongArray(BLOCK_SIZE)
  private val addresses = LongArray(BLOCK_SIZE)
  private val zeroBlock = LongArray(BLOCK_SIZE)

  fun hash(password: ByteArray, hashLength: Int): ByteArray {
    fillFirstBlocks(password, hashLength)

    for (pass in 0 until iterations) {
      for (slice in 0 until SLICES) {
        fillSegment(pass, slice)
      }
    }

    val lastBlock = ByteBuffer.allocate(BLOCK_SIZE * Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    lastBlock.asLongBuffer().put(memory, (laneLength - 1) * BLOCK_SIZE, BLOCK_SIZE)
    return longHash(lastBlock.array(), hashLength)
  }

  private fun fillFirstBlocks(password: ByteArray, hashLength: Int) {
    val parameters = littleEndian(LANES, hashLength, memoryKib, iterations, VERSION, TYPE_ID)
    // There is neither a secret nor associated data
    val seed = Blake2b.hash(
      Blake2b.MAX_HASH_LENGTH,
      parameters, littleEndian(password.size), password, littleEndian(salt.size), salt, littleEndian(0, 0)
    )

    for (index in 0 until 2) {
      val bytes = longHash(seed + littleEndian(index, 0), BLOCK_SIZE * Long.SIZE_BYTES)
      ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asLongBuffer().get(memory, index * BLOCK_SIZE, BLOCK_SIZE)
    }
  }

  private fun fillSegment(pass: Int, slice: Int) {
    val isDataIndependent = pass == 0 && slice < SLICES / 2
    val start = if (pass == 0 && slice == 0) 2 else 0

    if (isDataIndependent) {
      addressInput.fill(0L)
      longArrayOf(pass.toLong(), 0L, slice.toLong(), laneLength.toLong(), iterations.toLong(), TYPE_ID.toLong())
        .copyInto(addressInput)
      if (start != 0) {
        nextAddresses()
      }
    }

    for (index in start until segmentLength) {
      val current = slice * segmentLength + index
      val previous = if (current == 0) laneLength - 1 else current - 1

      val random = if (isDataIndependent) {
        if (index % BLOCK_SIZE == 0) {
          nextAddresses()
        }
        addresses[index % BLOCK_SIZE]
      } else {
        memory[previous * BLOCK_SIZE]
      }

      compress(
        first = memory,
        firstOffset = previous * BLOCK_SIZE,
        second = memory,
        secondOffset = referenceBlock(pass, slice, index, random) * BLOCK_SIZE,
        output = memory,
        outputOffset = current * BLOCK_SIZE,
        withXor = pass > 0
      )
    }
  }

  private fun referenceBlock(pass: Int, slice: Int, index: Int, random: Long): Int {
    val finishedLength = if (pass == 0) slice * segmentLength else laneLength - segmentLength
    val areaLength = finishedLength + index - 1

    val x = random and LOW_BITS
    val y = (x * x) ushr Int.SIZE_BITS
    val position = areaLength - 1 - ((areaLength * y) ushr Int.SIZE_BITS).toInt()
    val areaStart = if (pass == 0) 0 else (slice + 1) % SLICES * segmentLength

    return (areaStart + position) % laneLength
  }

  private fun nextAddresses() {
    addressInput[ADDRESS_COUNTER]++
    compress(zeroBlock, 0, addressInput, 0, addresses, 0, withXor = false)
    compress(zeroBlock, 0, addresses, 0, addresses, 0, withXor = false)
  }

  private fun compress(
    first: LongArray,
    firstOffset: Int,
    second: LongArray,
    secondOffset: Int,
    output: LongArray,
    outputOffset: Int,
    withXor: Boolean
  ) {
    val block = block
    for (i in 0 until BLOCK_SIZE) {
      block[i] = first[firstOffset + i] xor second[secondOffset + i]
    }

    for (row in 0 until 8) {
      val i = row * 16
      permute(block, i, i + 1, i + 2, i + 3, i + 4, i + 5, i + 6, i + 7)
    }
    for (column in 0 until 8) {
      val i = column * 2
      permute(block, i, i + 1, i + 16, i + 17, i + 32, i + 33, i + 48, i + 49)
    }

    for (i in 0 until BLOCK_SIZE) {
      val mixed = block[i] xor first[firstOffset + i] xor second[secondOffset + i]
      output[outputOffset + i] = if (withXor) output[outputOffset + i] xor mixed else mixed
    }
  }

  // The other half of the 16 values is always 8 values (in a row) or 64 values (in a column) after the first one
  private fun permute(v: LongArray, i0: Int, i1: Int, i2: Int, i3: Int, i4: Int, i5: Int, i6: Int, i7: Int) {
    val half = if (i2 - i1 == 1) 8 else 64

    mix(v, i0, i4, i0 + half, i4 + half)
    mix(v, i1, i5, i1 + half, i5 + half)
    mix(v, i2, i6, i2 + half, i6 + half)
    mix(v, i3, i7, i3 + half, i7 + half)

    mix(v, i0, i5, i2 + half, i7 + half)
    mix(v, i1, i6, i3 + half, i4 + half)
    mix(v, i2, i7, i0 + half, i5 + half)
    mix(v, i3, i4, i1 + half, i6 + half)
  }

  private fun mix(v: LongArray, ia: Int, ib: Int, ic: Int, id: Int) {
    var a = v[ia]
    var b = v[ib]
    var c = v[ic]
    var d = v[id]

    a += b + 2 * (a and LOW_BITS) * (b and LOW_BITS)
    d = (d xor a).rotateRight(32)
    c += d + 2 * (c and LOW_BITS) * (d and LOW_BITS)
    b = (b xor c).rotateRight(24)
    a += b + 2 * (a and LOW_BITS) * (b and LOW_BITS)
    d = (d xor a).rotateRight(16)
    c += d + 2 * (c and LOW_BITS) * (d and LOW_BITS)
    b = (b xor c).rotateRight(63)

    v[ia] = a
    v[ib] = b
    v[ic] = c
    v[id] = d
  }

  /**
   * H' of the specification
   * */
  private fun longHash(input: ByteArray, length: Int): ByteArray {
    val prefix = littleEndian(length)
    if (length <= Blake2b.MAX_HASH_LENGTH) {
      return Blake2b.hash(length, prefix, input)
    }

    val output = ByteArray(length)
    var hash = Blake2b.hash(Blake2b.MAX_HASH_LENGTH, prefix, input)
    var position = 0

    while (length - position > Blake2b.MAX_HASH_LENGTH) {
      hash.copyInto(output, position, 0, Blake2b.MAX_HASH_LENGTH / 2)
      position += Blake2b.MAX_HASH_LENGTH / 2
      hash = Blake2b.hash(minOf(length - position, Blake2b.MAX_HASH_LENGTH), hash)
    }

    hash.copyInto(output, position)
    return output
  }

  private fun littleEndian(vararg values: Int): ByteArray {
    val buffer = ByteBuffer.allocate(values.size * Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    values.forEach { value -> buffer.putInt(value) }
    return buffer.array()
  }

  companion object {
    private const val VERSION = 0x13
    private const val TYPE_ID = 2
    private const val LANES = 1
    private const val SLICES = 4

    // In longs
    private const val BLOCK_SIZE = 128
    private const val ADDRESS_COUNTER = 6
    private const val LOW_BITS = 0xFFFFFFFFL
  }
}

/**
 * Without a key, see https://www.rfc-editor.org/rfc/rfc7693
 * */
internal object Blake2b {
  const val MAX_HASH_LENGTH = 64
  private const val BLOCK_BYTES = 128
  private const val ROUNDS = 12

  private val IV = longArrayOf(
    0x6a09e667f3bcc908L, -0x4498517a7b3558c5L, 0x3c6ef372fe94f82bL, -0x5ab00ac5a0e2c90fL,
    0x510e527fade682d1L, -0x64fa9773d4c193e1L, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L
  )

  private val SIGMA = arrayOf(
    intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
    intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
    intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
    intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
    intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
    intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
    intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
    intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
    intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
    intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0)
  )

  fun hash(length: Int, vararg inputs: ByteArray): ByteArray {
    val inputLength = inputs.sumOf { input -> input.size }
    val blocksCount = ((inputLength + BLOCK_BYTES - 1) / BLOCK_BYTES).coerceAtLeast(1)
    val buffer = ByteBuffer.allocate(blocksCount * BLOCK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    inputs.forEach { input -> buffer.put(input) }
    buffer.rewind()

    val state = IV.copyOf()
    state[0] = state[0] xor 0x01010000L xor length.toLong()

    val message = LongArray(16)
    for (index in 0 until blocksCount) {
      for (i in message.indices) {
        message[i] = buffer.getLong()
      }
      val isLast = index == blocksCount - 1
      compress(state, message, if (isLast) inputLength.toLong() else (index + 1L) * BLOCK_BYTES, isLast)
    }

    val output = ByteBuffer.allocate(MAX_HASH_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
    output.asLongBuffer().put(state)
    return output.array().copyOf(length)
  }

  private fun compress(state: LongArray, message: LongArray, bytesCount: Long, isLast: Boolean) {
    val v = state + IV
    v[12] = v[12] xor bytesCount
    if (isLast) {
      v[14] = v[14].inv()
    }

    for (round in 0 until ROUNDS) {
      val sigma = SIGMA[round % SIGMA.size]
      for (i in 0 until 4) {
        mix(v, i, i + 4, i + 8, i + 12, message[sigma[i * 2]], message[sigma[i * 2 + 1]])
      }
      for (i in 0 until 4) {
        mix(v, i, 4 + (i + 1) % 4, 8 + (i + 2) % 4, 12 + (i + 3) % 4, message[sigma[i * 2 + 8]], message[sigma[i * 2 + 9]])
      }
    }

    for (i in state.indices) {
      state[i] = state[i] xor v[i] xor v[i + 8]
    }
  }

  private fun mix(v: LongArray, a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
    v[a] += v[b] + x
    v[d] = (v[d] xor v[a]).rotateRight(32)
    v[c] += v[d]
    v[b] = (v[b] xor v[c]).rotateRight(24)
    v[a] += v[b] + y
    v[d] = (v[d] xor v[a]).rotateRight(16)
    v[c] += v[d]
    v[b] = (v[b] xor v[c]).rotateRight(63)
  }
}
