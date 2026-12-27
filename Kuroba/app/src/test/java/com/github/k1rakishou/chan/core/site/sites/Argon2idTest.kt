package com.github.k1rakishou.chan.core.site.sites

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.Argon2id
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.Blake2b
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

class Argon2idTest {
  private val random = Random(1)

  @Test
  fun `the same hashes as bouncycastle`() {
    // The amounts that are not a multiple of 4 are rounded, every pass and slice has rules of its own
    listOf(8 to 1, 9 to 3, 64 to 1, 515 to 2, 1024 to 1, 1027 to 4, 4096 to 2, 16384 to 1).forEach { (memoryKib, iterations) ->
      val salt = random.nextBytes(16)
      val argon2 = Argon2id(salt, iterations, memoryKib)

      // The memory is not cleared between them
      listOf(0, 1, 6, 200).forEach { passwordLength ->
        val password = random.nextBytes(passwordLength)
        val hashLength = if (passwordLength == 200) 100 else 32
        val expected = expectedHash(password, salt, iterations, memoryKib, hashLength)
        assertArrayEquals("$memoryKib $iterations $passwordLength", expected, argon2.hash(password, hashLength))
      }
    }
  }

  @Test
  fun `blake2b of every length`() {
    listOf(0, 1, 127, 128, 129, 255, 256, 257, 1000).forEach { length ->
      val input = random.nextBytes(length)
      listOf(1, 32, 64).forEach { hashLength ->
        val digest = Blake2bDigest(hashLength * 8)
        digest.update(input, 0, length)
        val expected = ByteArray(hashLength).also { hash -> digest.doFinal(hash, 0) }

        val middle = length / 3
        assertArrayEquals(expected, Blake2b.hash(hashLength, input.copyOf(middle), input.copyOfRange(middle, length)))
      }
    }
  }

  private fun expectedHash(password: ByteArray, salt: ByteArray, iterations: Int, memoryKib: Int, length: Int): ByteArray {
    val generator = Argon2BytesGenerator()
    generator.init(
      Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withSalt(salt)
        .withParallelism(1)
        .withIterations(iterations)
        .withMemoryAsKB(memoryKib)
        .build()
    )
    return ByteArray(length).also { hash -> generator.generateBytes(password, hash) }
  }
}
