package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.IOException
import java.security.MessageDigest

/**
 * The proof-of-work the site asks every client to do after solving the captcha: for each sub-proof find a nonce such
 * that its argon2id hash starts with [Params.bits] zero bits.
 * */
object GigglegridPow {
  private const val HASH_LENGTH = 32
  private const val SALT_LENGTH = 16
  private const val MAX_NONCE = 500_000
  private const val MAX_WORKERS = 4
  private const val MAX_WORKERS_MEMORY_KIB = 64 * 1024
  private const val MAX_TIME_MS = 3L * 60 * 1000

  data class Params(
    val memoryKib: Int,
    val iterations: Int,
    val subProofs: Int,
    val bits: Int
  ) {
    // Don't let the server make us burn arbitrary amount of memory. Usually it's 16 MiB, 1 iteration, 8 proofs, 4 bits.
    fun validate() {
      val valid = memoryKib in 1024..MAX_WORKERS_MEMORY_KIB && iterations in 1..8 && subProofs in 1..32 && bits in 1..12
      if (!valid) {
        throw IOException("Unexpected proof-of-work parameters: $this")
      }
    }
  }

  suspend fun solve(seed: String, params: Params, maxTimeMs: Long = MAX_TIME_MS): List<String> {
    params.validate()

    return withTimeoutOrNull(maxTimeMs) { solveInternal(seed, params) }
      ?: throw IOException("Proof-of-work takes too long: $params")
  }

  private suspend fun solveInternal(seed: String, params: Params): List<String> {
    return withContext(Dispatchers.Default) {
      val workers = minOf(
        MAX_WORKERS,
        MAX_WORKERS_MEMORY_KIB / params.memoryKib,
        Runtime.getRuntime().availableProcessors()
      )
      val semaphore = Semaphore(workers.coerceAtLeast(1))

      (0 until params.subProofs)
        .map { index -> async { semaphore.withPermit { solveSubProof(seed, index, params) } } }
        .awaitAll()
    }
  }

  private suspend fun solveSubProof(seed: String, index: Int, params: Params): String = coroutineScope {
    val salt = MessageDigest.getInstance("SHA-256")
      .digest("$seed:$index".toByteArray())
      .copyOf(SALT_LENGTH)

    val generator = Argon2BytesGenerator()
    generator.init(
      Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withSalt(salt)
        .withParallelism(1)
        .withIterations(params.iterations)
        .withMemoryAsKB(params.memoryKib)
        .build()
    )

    val hash = ByteArray(HASH_LENGTH)

    for (nonce in 0 until MAX_NONCE) {
      ensureActive()

      generator.generateBytes(nonce.toString().toByteArray(), hash)
      if (leadingZeroBits(hash) >= params.bits) {
        return@coroutineScope nonce.toString()
      }
    }

    throw IOException("Failed to solve proof-of-work #${index + 1}")
  }

  private fun leadingZeroBits(hash: ByteArray): Int {
    var bits = 0

    for (byte in hash) {
      val value = byte.toInt() and 0xFF
      if (value != 0) {
        return bits + Integer.numberOfLeadingZeros(value) - 24
      }

      bits += 8
    }

    return bits
  }
}
