package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityListener
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridMahjong
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * A table of riichi mahjong: watching and playing.
 * */
class GigglegridMahjongController(
  context: Context,
  private val features: GigglegridFeatures,
  private val postDescriptor: PostDescriptor,
  private val solveCaptcha: (onFinished: (Boolean) -> Unit) -> Unit,
  private val openSitePage: () -> Unit
) : GigglegridDialogController(context) {
  private var table by mutableStateOf<GigglegridMahjong?>(null)
  private var receivedAt by mutableLongStateOf(0L)
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)
  private var isDeclaringRiichi by mutableStateOf(false)
  private var selectedTile by mutableStateOf<Int?>(null)

  private var listenJob: Job? = null

  override val title: String = getString(R.string.gigglegrid_game)

  private val visibilityListener = ApplicationVisibilityListener { visibility ->
    if (visibility.isInBackground()) {
      listenJob?.cancel()
    } else {
      listen()
    }
  }

  override fun onCreate() {
    super.onCreate()
    applicationVisibilityManager.addListener(visibilityListener)
    listen()
  }

  override fun onDestroy() {
    super.onDestroy()
    applicationVisibilityManager.removeListener(visibilityListener)
  }

  private fun listen() {
    listenJob?.cancel()
    listenJob = launchCatching(onError = { throwable -> error = throwable.errorMessageOrClassName() }) {
      while (true) {
        try {
          show(features.mahjong(postDescriptor))
          features.mahjongEvents(postDescriptor).collect { newTable -> show(newTable) }
        } catch (error: IOException) {
          if (table == null) {
            throw error
          }

          Logger.error(TAG) { "Lost the events of the table: ${error.message}" }
        }

        delay(REFRESH_INTERVAL_MS)
      }
    }
  }

  private fun show(newTable: GigglegridMahjong) {
    table = newTable
    receivedAt = SystemClock.elapsedRealtime()

    if (newTable.actions.riichiDiscards.isEmpty()) {
      isDeclaringRiichi = false
    }
    if (selectedTile?.let { tile -> newTable.canDiscard(tile, isDeclaringRiichi) } != true) {
      selectedTile = null
    }
  }

  private fun request(onPassRequired: () -> Unit = {}, block: suspend () -> GigglegridMahjong) {
    if (isLoading) {
      return
    }

    isLoading = true
    error = null

    launchCatching(onError = { throwable ->
      isLoading = false
      error = throwable.errorMessageOrClassName()

      if (throwable is GigglegridPostingClient.ApiException && throwable.isPassRequired) {
        onPassRequired()
      }
    }) {
      show(block())
      isLoading = false
    }
  }

  private fun join(canSolveCaptcha: Boolean = true) {
    request(
      onPassRequired = {
        if (canSolveCaptcha) {
          solveCaptcha { success -> if (success) join(canSolveCaptcha = false) }
        }
      },
      block = { features.joinMahjong(postDescriptor) }
    )
  }

  private fun move(move: GigglegridMahjong.Move) = request { features.moveMahjong(postDescriptor, move) }

  private fun onTileClicked(tile: Int) {
    // The first tap only selects it, a wrong one can't be taken back
    if (selectedTile != tile) {
      selectedTile = tile
      return
    }

    selectedTile = null
    move(GigglegridMahjong.Move.Discard(tile, isDeclaringRiichi))
    isDeclaringRiichi = false
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val chanTheme = LocalChanTheme.current
    val currentTable = table

    if (currentTable == null) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = error == null,
        onRetry = {
          error = null
          listen()
        }
      )
    } else {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .weight(weight = 1f, fill = false)
          .verticalScroll(rememberScrollState())
          .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        if (currentTable.title.isNotEmpty()) {
          KurobaComposeText(text = currentTable.title, fontWeight = FontWeight.SemiBold)
        }

        BuildStatus(currentTable)
        currentTable.players.forEach { player -> BuildPlayer(currentTable, player) }
        currentTable.roundResult?.let { result -> BuildRoundResult(currentTable, result) }

        currentTable.standings.forEach { standing ->
          KurobaComposeText(text = "#${standing.rank} ${standing.handle}: ${standing.score} (${signed(standing.delta)})")
        }
      }

      currentTable.viewer?.let { viewer -> BuildHand(currentTable, viewer) }
      error?.let { message -> KurobaComposeText(text = message, color = chanTheme.errorColorCompose, fontSize = 12.ktu) }
      BuildActions(currentTable)
    }

    FlowRow(modifier = Modifier.align(Alignment.End)) {
      KurobaComposeTextBarButton(
        text = getString(R.string.gigglegrid_open_site_page),
        onClick = {
          pop()
          openSitePage()
        }
      )

      if (currentTable != null && currentTable.phase != GigglegridMahjong.Phase.Finished) {
        BuildTableButtons(currentTable)
      }
    }
  }

  @Composable
  private fun BuildTableButtons(table: GigglegridMahjong) {
    if (table.isHost) {
      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_mahjong_end),
        onClick = { request { features.endMahjong(postDescriptor) } }
      )
    }

    if (table.viewerSeat != null) {
      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_vc_leave),
        onClick = { request { features.leaveMahjong(postDescriptor) } }
      )
    } else if (table.phase == GigglegridMahjong.Phase.Lobby || table.hasBots) {
      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_mahjong_join),
        onClick = { join() }
      )
    }

    if (table.phase == GigglegridMahjong.Phase.Lobby && (table.viewerSeat != null || table.isHost)) {
      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_mahjong_start),
        onClick = { request { features.startMahjong(postDescriptor) } }
      )
    }
  }

  @Composable
  private fun BuildStatus(table: GigglegridMahjong) {
    val phase = when (table.phase) {
      GigglegridMahjong.Phase.Pending -> getString(R.string.gigglegrid_mahjong_pending)
      GigglegridMahjong.Phase.Lobby -> getString(R.string.gigglegrid_mahjong_lobby)
      GigglegridMahjong.Phase.Turn -> getString(
        R.string.gigglegrid_mahjong_turn,
        table.players.getOrNull(table.turnSeat)?.handle.orEmpty()
      )
      GigglegridMahjong.Phase.Claim -> getString(R.string.gigglegrid_mahjong_claim)
      GigglegridMahjong.Phase.RoundEnd -> getString(R.string.gigglegrid_mahjong_round_end)
      GigglegridMahjong.Phase.Finished -> getString(R.string.gigglegrid_mahjong_finished)
    }

    var secondsLeft by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(receivedAt, table.timeLeftMs) {
      while (true) {
        secondsLeft = table.timeLeftMs
          ?.let { timeLeft -> ((timeLeft - (SystemClock.elapsedRealtime() - receivedAt)) / 1000).coerceAtLeast(0) }
        delay(500)
      }
    }

    KurobaComposeText(
      text = listOfNotNull(phase, secondsLeft?.let { seconds -> "$seconds s" }).joinToString(separator = " \u00B7 "),
      fontWeight = FontWeight.SemiBold
    )

    if (table.phase == GigglegridMahjong.Phase.Pending || table.phase == GigglegridMahjong.Phase.Lobby) {
      return
    }

    val roundWind = getString(if (table.roundWind == 0) R.string.gigglegrid_mahjong_east else R.string.gigglegrid_mahjong_south)
    KurobaComposeText(
      text = getString(R.string.gigglegrid_mahjong_round, "$roundWind ${table.roundNumber + 1}", table.wallRemaining),
      fontSize = 12.ktu
    )
    BuildTiles(table, table.doraIndicators)
  }

  @Composable
  private fun BuildPlayer(table: GigglegridMahjong, player: GigglegridMahjong.Player) {
    val chanTheme = LocalChanTheme.current
    val isTheirTurn = table.phase == GigglegridMahjong.Phase.Turn && table.turnSeat == player.seat

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(chanTheme.backColorSecondaryCompose)
        .padding(4.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      val name = when {
        player.isOpen -> getString(R.string.gigglegrid_mahjong_open_seat)
        player.seat == table.viewerSeat -> getString(R.string.gigglegrid_vc_you, player.handle)
        else -> player.handle
      }

      KurobaComposeText(
        text = listOfNotNull(
          "${player.wind} $name",
          player.score.toString().takeIf { !player.isOpen },
          getString(R.string.gigglegrid_mahjong_bot).takeIf { player.isBot },
          getString(R.string.gigglegrid_mahjong_riichi).takeIf { player.isRiichi },
          getString(R.string.gigglegrid_mahjong_tiles, player.handCount).takeIf { player.handCount > 0 }
        ).joinToString(separator = " \u00B7 "),
        color = if (isTheirTurn) chanTheme.accentColorCompose else null,
        fontSize = 13.ktu
      )

      player.melds.forEach { meld -> BuildTiles(table, meld) }

      FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        player.discards.forEach { discard ->
          BuildTile(
            text = tileName(discard.tile / GigglegridMahjong.TILES_OF_KIND),
            color = tileColor(table, discard.tile),
            isMarked = discard.isRiichi || discard.tile == table.lastDiscard
          )
        }
      }
    }
  }

  @Composable
  private fun BuildHand(table: GigglegridMahjong, viewer: GigglegridMahjong.Player) {
    FlowRow(
      modifier = Modifier.padding(vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
      (viewer.hand + listOfNotNull(viewer.drawnTile)).distinct().forEach { tile ->
        BuildTile(
          text = tileName(tile / GigglegridMahjong.TILES_OF_KIND) + if (tile == viewer.drawnTile) "+" else "",
          color = tileColor(table, tile),
          isMarked = tile == selectedTile,
          isBig = true,
          isEnabled = !isLoading && table.canDiscard(tile, isDeclaringRiichi),
          onClick = { onTileClicked(tile) }
        )
      }
    }
  }

  @Composable
  private fun BuildActions(table: GigglegridMahjong) {
    val actions = table.actions
    val note = when {
      isDeclaringRiichi -> getString(R.string.gigglegrid_mahjong_choose_riichi)
      actions.canDiscard -> getString(R.string.gigglegrid_mahjong_choose_tile)
      else -> null
    }
    val waits = actions.waits.joinToString { tileType -> tileName(tileType) }

    val notes = listOfNotNull(
      note,
      getString(R.string.gigglegrid_mahjong_waits, waits).takeIf { waits.isNotEmpty() },
      getString(R.string.gigglegrid_mahjong_furiten).takeIf { actions.isFuriten }
    )
    if (notes.isNotEmpty()) {
      KurobaComposeText(text = notes.joinToString(separator = " \u00B7 "), fontSize = 12.ktu)
    }

    val moves = buildList {
      if (actions.canTsumo) {
        add(getString(R.string.gigglegrid_mahjong_tsumo) to GigglegridMahjong.Move.Tsumo)
      }
      if (actions.canRon) {
        add(getString(R.string.gigglegrid_mahjong_ron) to GigglegridMahjong.Move.Ron)
      }
      actions.ponOptions.forEach { tiles ->
        add("${getString(R.string.gigglegrid_mahjong_pon)} ${names(tiles)}" to GigglegridMahjong.Move.Pon(tiles))
      }
      actions.chiOptions.forEach { tiles ->
        add("${getString(R.string.gigglegrid_mahjong_chi)} ${names(tiles)}" to GigglegridMahjong.Move.Chi(tiles))
      }
      actions.kanOptions.forEach { kan ->
        add("${getString(R.string.gigglegrid_mahjong_kan)} ${tileName(kan.tileType)}" to GigglegridMahjong.Move.DeclareKan(kan))
      }
      if (actions.canPass) {
        add(getString(R.string.gigglegrid_mahjong_pass) to GigglegridMahjong.Move.Pass)
      }
      if (table.viewerSeat != null && table.roundResult?.isViewerReady == false && table.phase == GigglegridMahjong.Phase.RoundEnd) {
        add(getString(R.string.gigglegrid_mahjong_next_round) to GigglegridMahjong.Move.NextRound)
      }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      if (actions.riichiDiscards.isNotEmpty()) {
        GigglegridChip(
          text = getString(R.string.gigglegrid_mahjong_riichi),
          selected = isDeclaringRiichi,
          enabled = !isLoading,
          onClick = {
            isDeclaringRiichi = !isDeclaringRiichi
            selectedTile = null
          }
        )
      }

      moves.forEach { (text, move) -> GigglegridChip(text = text, enabled = !isLoading, onClick = { move(move) }) }
    }
  }

  @Composable
  private fun BuildRoundResult(table: GigglegridMahjong, result: GigglegridMahjong.RoundResult) {
    if (result.winners.isEmpty()) {
      KurobaComposeText(text = getString(R.string.gigglegrid_mahjong_draw), fontWeight = FontWeight.SemiBold)
    }

    result.winners.forEach { winner ->
      KurobaComposeText(
        text = getString(R.string.gigglegrid_mahjong_winner, winner.handle, winner.points, winner.han, winner.fu),
        fontWeight = FontWeight.SemiBold
      )
      KurobaComposeText(text = winner.yaku.joinToString(), fontSize = 12.ktu)
      BuildTiles(table, winner.hand)
    }

    KurobaComposeText(
      text = table.players.zip(result.scoreChanges).joinToString { (player, change) -> "${player.handle} ${signed(change)}" },
      fontSize = 12.ktu
    )
  }

  @Composable
  private fun BuildTiles(table: GigglegridMahjong, tiles: List<Int>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      tiles.forEach { tile -> BuildTile(tileName(tile / GigglegridMahjong.TILES_OF_KIND), tileColor(table, tile)) }
    }
  }

  @Composable
  private fun BuildTile(
    text: String,
    color: Color,
    isMarked: Boolean = false,
    isBig: Boolean = false,
    isEnabled: Boolean = false,
    onClick: (() -> Unit)? = null
  ) {
    val shape = remember { RoundedCornerShape(3.dp) }
    val accentColor = LocalChanTheme.current.accentColorCompose
    val clickModifier = if (onClick != null) {
      Modifier.kurobaClickable(enabled = isEnabled, bounded = true, onClick = onClick)
    } else {
      Modifier
    }

    Box(
      modifier = Modifier
        .background(if (isEnabled || onClick == null) TILE_COLOR else DISABLED_TILE_COLOR, shape)
        .border(if (isMarked) 2.dp else 1.dp, if (isMarked) accentColor else Color.Gray, shape)
        .then(clickModifier)
        .defaultMinSize(minWidth = if (isBig) 40.dp else 24.dp, minHeight = if (isBig) 48.dp else 24.dp)
        .padding(horizontal = 3.dp),
      contentAlignment = Alignment.Center
    ) {
      KurobaComposeText(
        text = text,
        color = color,
        fontSize = (if (isBig) 16 else 11).ktu.fixedSize(),
        fontWeight = FontWeight.SemiBold,
        maxLines = 1
      )
    }
  }

  private fun names(tiles: List<Int>): String {
    return tiles.joinToString(separator = " ") { tile -> tileName(tile / GigglegridMahjong.TILES_OF_KIND) }
  }

  private fun signed(number: Long): String = if (number > 0) "+$number" else number.toString()

  private fun tileColor(table: GigglegridMahjong, tile: Int): Color {
    if (table.redFives && GigglegridMahjong.isRedFive(tile)) {
      return Color.Red
    }

    return SUIT_COLORS[(tile / GigglegridMahjong.TILES_OF_KIND / 9).coerceIn(SUIT_COLORS.indices)]
  }

  companion object {
    private const val TAG = "GigglegridMahjongController"
    private const val REFRESH_INTERVAL_MS = 5_000L
    private val TILE_COLOR = Color(0xFFF5F0E0)
    private val DISABLED_TILE_COLOR = Color(0xFFBDB8A8)

    // Characters, dots, bamboos and everything else
    private val SUIT_COLORS = listOf(Color(0xFF5B1A8C), Color(0xFF0B4F9E), Color(0xFF1B6E2C), Color(0xFF222222))
    private val HONORS = listOf("E", "S", "W", "N", "Wh", "Gr", "Rd")

    /**
     * @param tileType from 0 to 33
     * */
    internal fun tileName(tileType: Int): String {
      val number = tileType % 9 + 1
      return when (tileType) {
        in 0..8 -> "${number}m"
        in 9..17 -> "${number}p"
        in 18..26 -> "${number}s"
        else -> HONORS.getOrElse(tileType - 27) { "?" }
      }
    }
  }
}
