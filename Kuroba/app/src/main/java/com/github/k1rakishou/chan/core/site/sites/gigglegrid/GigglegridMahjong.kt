package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.array
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * A table of riichi mahjong. The site knows the rules and tells what can be done, the app only shows it.
 * */
data class GigglegridMahjong(
  val title: String,
  val phase: Phase,
  val redFives: Boolean,
  val roundWind: Int,
  val roundNumber: Int,
  val turnSeat: Int,
  val wallRemaining: Int,
  val doraIndicators: List<Int>,
  val players: List<Player>,
  val viewerSeat: Int?,
  val isHost: Boolean,
  val lastDiscard: Int?,
  val actions: Actions,
  // Since the moment when the state was received
  val timeLeftMs: Long?,
  val roundResult: RoundResult?,
  val standings: List<Standing>
) {
  enum class Phase(val value: String) {
    Pending("pending"),
    Lobby("lobby"),
    Turn("turn"),
    Claim("claim"),
    RoundEnd("round_end"),
    Finished("finished")
  }

  val viewer: Player?
    get() = players.firstOrNull { player -> player.seat == viewerSeat }
  val hasBots: Boolean
    get() = players.any { player -> player.isBot }

  fun canDiscard(tile: Int, riichi: Boolean): Boolean {
    val player = viewer
      ?: return false

    return actions.canDiscard
      && (tile in player.hand || tile == player.drawnTile)
      // Only the drawn tile can be discarded after riichi
      && (!player.isRiichi || player.drawnTile == null || tile == player.drawnTile)
      && (!riichi || tile in actions.riichiDiscards)
  }

  data class Player(
    val seat: Int,
    val wind: String,
    val handle: String,
    val isOpen: Boolean,
    val isBot: Boolean,
    val score: Long,
    val isRiichi: Boolean,
    val handCount: Int,
    val hand: List<Int>,
    val drawnTile: Int?,
    val discards: List<Discard>,
    val melds: List<List<Int>>
  )

  data class Discard(val tile: Int, val isRiichi: Boolean)

  data class Actions(
    val canDiscard: Boolean = false,
    val canTsumo: Boolean = false,
    val canRon: Boolean = false,
    val canPass: Boolean = false,
    val isFuriten: Boolean = false,
    val riichiDiscards: List<Int> = emptyList(),
    val ponOptions: List<List<Int>> = emptyList(),
    val chiOptions: List<List<Int>> = emptyList(),
    val kanOptions: List<Kan> = emptyList(),
    val waits: List<Int> = emptyList()
  )

  data class Kan(val kind: String, val tileType: Int)

  data class RoundResult(val winners: List<Winner>, val scoreChanges: List<Long>, val isViewerReady: Boolean)

  data class Winner(val handle: String, val hand: List<Int>, val yaku: List<String>, val han: Long, val fu: Long, val points: Long)

  data class Standing(val rank: Long, val handle: String, val score: Long, val delta: Long)

  sealed class Move(val type: String) {
    data class Discard(val tile: Int, val riichi: Boolean) : Move("discard")
    data class Pon(val tiles: List<Int>) : Move("pon")
    data class Chi(val tiles: List<Int>) : Move("chi")
    data class DeclareKan(val kan: Kan) : Move("kan")
    data object Tsumo : Move("tsumo")
    data object Ron : Move("ron")
    data object Pass : Move("pass")
    data object NextRound : Move("next_round")

    fun toJson(): JsonObject {
      val json = JsonObject()
      json.addProperty("type", type)

      when (this) {
        is Discard -> {
          json.addProperty("tile", tile)
          if (riichi) {
            json.addProperty("riichi", true)
          }
        }
        is Pon -> json.add("tiles", tiles.toJsonArray())
        is Chi -> json.add("tiles", tiles.toJsonArray())
        is DeclareKan -> {
          json.addProperty("kind", kan.kind)
          json.addProperty("tile_type", kan.tileType)
        }
        Tsumo,
        Ron,
        Pass,
        NextRound -> Unit
      }

      return json
    }

    private fun List<Int>.toJsonArray(): JsonArray = JsonArray().also { array -> forEach { tile -> array.add(tile) } }
  }

  companion object {
    const val TILES_OF_KIND = 4
    private const val PLAYERS = 4
    private const val MAX_TILE = 135
    private const val MAX_TILE_TYPE = 33
    private const val MAX_LIST_SIZE = 40
    private const val MAX_TIME_LEFT_MS = 60L * 60 * 1000
    private val RED_FIVES = setOf(16, 52, 88)
    private val KAN_KINDS = setOf("ankan", "kakan", "daiminkan")

    fun isRedFive(tile: Int): Boolean = tile in RED_FIVES

    /**
     * @return null if it's not a table with four seats
     * */
    fun parse(json: JsonObject?): GigglegridMahjong? {
      if (json == null) {
        return null
      }

      val game = json.obj("game") ?: return null
      val phase = Phase.entries.firstOrNull { phase -> phase.value == json.string("phase") } ?: return null

      val players = json.array("players").take(PLAYERS).mapIndexed { seat, player -> parsePlayer(seat, player) }
      if (players.size != PLAYERS) {
        return null
      }

      val viewerSeat = game.numberOrNull("viewer_seat", PLAYERS - 1)
      val deadline = json.string("turn_deadline_ms")?.toLongOrNull()

      return GigglegridMahjong(
        title = game.string("title").orEmpty().singleLine(80),
        phase = phase,
        redFives = game.boolean("red_fives"),
        roundWind = json.long("round_wind").coerceIn(0, 1).toInt(),
        roundNumber = json.long("round_number").coerceIn(0, 3).toInt(),
        turnSeat = json.long("turn_seat").coerceIn(0, 3).toInt(),
        wallRemaining = json.long("wall_remaining").coerceIn(0, MAX_TILE + 1L).toInt(),
        doraIndicators = json.tiles("dora_indicators"),
        players = players,
        viewerSeat = viewerSeat,
        isHost = game.boolean("is_host"),
        lastDiscard = json.obj("last_discard").numberOrNull("tile", MAX_TILE),
        actions = json.obj("available_actions")?.let { actions -> parseActions(actions) } ?: Actions(),
        timeLeftMs = deadline?.let { (it - json.long("server_now_ms")).coerceIn(0, MAX_TIME_LEFT_MS) },
        roundResult = json.obj("round_result")?.let { result -> parseRoundResult(result, viewerSeat) },
        standings = json.array("final_standings").take(PLAYERS).map { standing ->
          Standing(
            rank = standing.long("rank"),
            handle = standing.handle(),
            score = standing.long("score"),
            delta = standing.long("delta")
          )
        }
      )
    }

    private fun parsePlayer(seat: Int, player: JsonObject): Player {
      return Player(
        seat = seat,
        wind = player.string("seat_wind").orEmpty().take(1),
        handle = player.handle(),
        isOpen = player.string("kind") == "open",
        isBot = player.string("kind") == "bot",
        score = player.long("score"),
        isRiichi = player.boolean("is_riichi"),
        handCount = player.long("hand_count").coerceIn(0, 14).toInt(),
        hand = player.tiles("hand"),
        drawnTile = player.numberOrNull("drawn_tile", MAX_TILE),
        discards = player.array("discards")
          .take(MAX_LIST_SIZE)
          .filter { discard -> !discard.boolean("was_called") }
          .mapNotNull { discard -> discard.numberOrNull("tile", MAX_TILE)?.let { Discard(it, discard.boolean("is_riichi")) } },
        melds = player.array("melds").take(PLAYERS).map { meld -> meld.tiles("tiles") }
      )
    }

    private fun parseActions(actions: JsonObject): Actions {
      return Actions(
        canDiscard = actions.boolean("can_discard"),
        canTsumo = actions.boolean("can_tsumo"),
        canRon = actions.boolean("can_ron"),
        canPass = actions.boolean("can_pass"),
        isFuriten = actions.boolean("is_furiten"),
        riichiDiscards = actions.tiles("riichi_discards"),
        ponOptions = actions.pairs("pon_options"),
        chiOptions = actions.pairs("chi_options"),
        kanOptions = actions.array("kan_options").take(MAX_LIST_SIZE).mapNotNull { kan ->
          val kind = kan.string("kind")?.takeIf { kind -> kind in KAN_KINDS } ?: return@mapNotNull null
          return@mapNotNull kan.numberOrNull("tile_type", MAX_TILE_TYPE)?.let { tileType -> Kan(kind, tileType) }
        },
        waits = actions.array("waits").take(MAX_LIST_SIZE).mapNotNull { wait -> wait.numberOrNull("tile_type", MAX_TILE_TYPE) }
      )
    }

    private fun parseRoundResult(result: JsonObject, viewerSeat: Int?): RoundResult {
      return RoundResult(
        winners = result.array("winners").take(PLAYERS).map { winner ->
          Winner(
            handle = winner.handle(),
            hand = winner.tiles("hand") + listOfNotNull(winner.numberOrNull("winning_tile", MAX_TILE)),
            yaku = winner.array("yaku").take(MAX_LIST_SIZE).map { yaku -> yaku.string("name_en").orEmpty().singleLine(40) },
            han = winner.long("han"),
            fu = winner.long("fu"),
            points = winner.long("points")
          )
        },
        scoreChanges = result.numbers("score_deltas").take(PLAYERS),
        isViewerReady = viewerSeat != null && viewerSeat.toLong() in result.numbers("ready_seats")
      )
    }

    private fun JsonObject.handle(): String = string("handle").orEmpty().singleLine(64)

    private fun JsonObject?.numberOrNull(name: String, max: Int): Int? {
      return string(name)?.toIntOrNull()?.takeIf { number -> number in 0..max }
    }

    private fun JsonElement?.numbers(): List<Long> {
      return this?.takeIf { element -> element.isJsonArray }?.asJsonArray
        ?.take(MAX_LIST_SIZE)
        ?.mapNotNull { element -> element.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull() }
        .orEmpty()
    }

    private fun JsonElement?.tiles(): List<Int> = numbers().filter { tile -> tile in 0..MAX_TILE }.map { tile -> tile.toInt() }

    private fun JsonObject.numbers(name: String): List<Long> = get(name).numbers()

    private fun JsonObject.tiles(name: String): List<Int> = get(name).tiles()

    private fun JsonObject.pairs(name: String): List<List<Int>> {
      return get(name)?.takeIf { element -> element.isJsonArray }?.asJsonArray
        ?.take(MAX_LIST_SIZE)
        ?.map { pair -> pair.tiles() }
        ?.filter { pair -> pair.size == 2 }
        .orEmpty()
    }
  }
}
