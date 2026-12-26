package com.github.k1rakishou.chan.features.gigglegrid.oekaki

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridChip
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogButtons
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridFiles
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeSlider
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.roundToInt

class OekakiController(
  context: Context,
  private val onDrawn: (File) -> Unit
) : GigglegridDialogController(context) {
  private var drawing = OekakiDrawing(CANVAS_SIZES.first().width, CANVAS_SIZES.first().height)
  private var bitmap = createBitmap(drawing)
  private var previousFrameBitmap: Bitmap? = null

  // Changes every time something was drawn
  private var version by mutableStateOf(0)
  private var tool by mutableStateOf(Tool.Brush)
  private var color by mutableStateOf(PALETTE.first())
  private var hsv by mutableStateOf(floatArrayOf(0f, 1f, 1f))
  private var size by mutableStateOf(4)
  private var roundBrush by mutableStateOf(true)
  private var halftone by mutableStateOf(false)
  private var tone by mutableStateOf(6)
  private var stabilizerStrength by mutableStateOf(3)
  private var fps by mutableStateOf(10)
  private var showPreviousFrame by mutableStateOf(true)
  private var isPlaying by mutableStateOf(false)
  private var isSaving by mutableStateOf(false)
  private var playJob: Job? = null
  private var isDrawing = false
  private var boilPhase = 0
  private var stabilizer = OekakiLineStabilizer(strength = 1, startX = 0f, startY = 0f)

  override val title: String = getString(R.string.gigglegrid_oekaki)
  override val closableByClickingOutside = mutableStateOf(false)
  override val isFullScreen: Boolean = true

  override fun onCreate() {
    super.onCreate()

    controllerScope.launch {
      while (true) {
        delay(OekakiLineBoil.PHASE_DURATION_MS)
        boilPhase = (boilPhase + 1) % OekakiLineBoil.PHASES_COUNT

        if (!isPlaying && !isSaving && drawing.hasLineBoilInFrame(drawing.currentFrame)) {
          redraw()
        }
      }
    }
  }

  override fun onBack(): Boolean {
    onCloseClicked()
    return true
  }

  override fun onCloseClicked() {
    if (drawing.isEmpty) {
      pop()
      return
    }

    dialogFactory.createSimpleConfirmationDialog(
      context = context,
      titleTextId = R.string.gigglegrid_oekaki_discard,
      positiveButtonText = getString(R.string.gigglegrid_oekaki_discard_confirm),
      onPositiveButtonClickListener = { pop() }
    )
  }

  private fun changeSize(size: IntSize) {
    val change = {
      stopPlaying()
      drawing = OekakiDrawing(size.width, size.height)
      bitmap = createBitmap(drawing)
      redraw()
    }

    if (drawing.isEmpty) {
      change()
      return
    }

    dialogFactory.createSimpleConfirmationDialog(
      context = context,
      titleTextId = R.string.gigglegrid_oekaki_discard,
      positiveButtonText = getString(R.string.gigglegrid_oekaki_discard_confirm),
      onPositiveButtonClickListener = { change() }
    )
  }

  private fun redraw(frame: Int = drawing.currentFrame) {
    val unmovedLayer = if (isDrawing) drawing.currentLayer else null
    bitmap.setPixels(drawing.compose(frame, boilPhase, unmovedLayer), 0, drawing.width, 0, 0, drawing.width, drawing.height)

    previousFrameBitmap = if (showPreviousFrame && !isPlaying && frame > 0) {
      createBitmap(drawing).also { previous ->
        previous.setPixels(drawing.compose(frame - 1), 0, drawing.width, 0, 0, drawing.width, drawing.height)
      }
    } else {
      null
    }

    ++version
  }

  private fun edit(change: OekakiDrawing.() -> Unit) {
    if (isPlaying || isSaving) {
      return
    }

    drawing.change()
    redraw()
  }

  private fun togglePlaying() {
    if (isPlaying) {
      stopPlaying()
      return
    }

    isPlaying = true
    playJob = launchCatching {
      var frame = 0
      while (true) {
        redraw(frame)
        frame = (frame + 1) % drawing.framesCount
        delay(1000L / fps)
      }
    }
  }

  private fun stopPlaying() {
    playJob?.cancel()
    playJob = null
    isPlaying = false
    redraw()
  }

  private fun onStrokeStart(point: Offset) {
    if (tool == Tool.Fill) {
      edit {
        beginChange()
        fill(point.x.toInt(), point.y.toInt(), color, currentTone())
      }
      return
    }

    isDrawing = true
    stabilizer = OekakiLineStabilizer(stabilizerStrength, point.x, point.y)
    edit { beginChange() }
    if (tool != Tool.Move) {
      drawLine(point.x, point.y)
    }
  }

  private fun onStrokeMove(start: Offset, current: Offset) {
    when (tool) {
      Tool.Fill -> return
      Tool.Move -> edit { moveLayer((current.x - start.x).roundToInt(), (current.y - start.y).roundToInt()) }
      Tool.Pencil,
      Tool.Brush,
      Tool.Eraser -> {
        val fromX = stabilizer.x
        val fromY = stabilizer.y
        stabilizer.moveTo(current.x, current.y)
        drawLine(fromX, fromY)
      }
    }
  }

  private fun onStrokeEnd() {
    if (!isDrawing) {
      return
    }

    if (tool != Tool.Move && tool != Tool.Fill) {
      var fromX = stabilizer.x
      var fromY = stabilizer.y
      stabilizer.finish {
        drawLine(fromX, fromY)
        fromX = stabilizer.x
        fromY = stabilizer.y
      }
    }

    isDrawing = false
    redraw()
  }

  private fun drawLine(fromX: Float, fromY: Float) {
    val brush = OekakiDrawing.Brush(
      color = if (tool == Tool.Eraser) 0 else color,
      size = if (tool == Tool.Pencil) 1 else size,
      round = roundBrush,
      tone = if (tool == Tool.Brush) currentTone() else OekakiDrawing.SOLID_TONE
    )

    edit { drawLine(fromX.toInt(), fromY.toInt(), stabilizer.x.toInt(), stabilizer.y.toInt(), brush) }
  }

  private fun currentTone(): Int = if (halftone) tone else OekakiDrawing.SOLID_TONE

  private fun save() {
    if (isSaving) {
      return
    }

    if (drawing.isEmpty) {
      showErrorToast(R.string.gigglegrid_oekaki_empty)
      return
    }

    stopPlaying()
    isSaving = true

    launchCatching(onError = { error ->
      isSaving = false
      showError(error)
    }) {
      val file = withContext(Dispatchers.Default) {
        val file = GigglegridFiles.newDrawingFile(context.applicationContext, drawing.isAnimated)

        file.outputStream().buffered().use { stream ->
          if (drawing.isAnimated) {
            GifEncoder.encode(drawing.width, drawing.height, createGifFrames(drawing, fps), stream, EXPORT_SCALE)
          } else {
            saveImage(stream)
          }
        }

        return@withContext file
      }

      onDrawn(file)
      pop()
    }
  }

  private fun saveImage(stream: OutputStream) {
    val result = createBitmap(drawing)
    result.setPixels(drawing.compose(), 0, drawing.width, 0, 0, drawing.width, drawing.height)

    val scaled = Bitmap.createScaledBitmap(result, drawing.width * EXPORT_SCALE, drawing.height * EXPORT_SCALE, false)
    if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
      throw IOException("Failed to save the drawing")
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    // Everything below depends on the drawing which is not a compose state
    version

    BuildCanvas()

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .verticalScroll(rememberScrollState())
    ) {
      BuildTools()
      BuildColors()
      BuildLayers()
      BuildFrames()
      BuildSizes()
    }

    GigglegridDialogButtons {
      KurobaComposeTextBarButton(text = getString(R.string.undo), enabled = drawing.canUndo, onClick = { edit { undo() } })
      KurobaComposeTextBarButton(
        text = getString(R.string.gigglegrid_oekaki_redo),
        enabled = drawing.canRedo,
        onClick = { edit { redo() } }
      )
      KurobaComposeTextBarButton(text = getString(R.string.clear), onClick = { edit { clear() } })
      KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_attach), enabled = !isSaving, onClick = { save() })
    }
  }

  @Composable
  private fun ColumnScope.BuildCanvas() {
    val currentDrawing = drawing

    Canvas(
      modifier = Modifier
        .align(Alignment.CenterHorizontally)
        // The tools get everything that is left
        .heightIn(max = (LocalConfiguration.current.screenHeightDp * MAX_CANVAS_HEIGHT_PART).dp)
        .aspectRatio(currentDrawing.width.toFloat() / currentDrawing.height)
        .border(1.dp, Color.Gray)
        .pointerInput(currentDrawing) {
          fun toPixels(position: Offset): Offset {
            val scale = currentDrawing.width / this.size.width.coerceAtLeast(1).toFloat()
            return Offset(position.x * scale, position.y * scale)
          }

          awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()

            val start = toPixels(down.position)
            var previous = start
            onStrokeStart(start)

            while (true) {
              val change = awaitPointerEvent().changes.firstOrNull { change -> change.id == down.id }
              if (change == null || !change.pressed) {
                onStrokeEnd()
                break
              }

              change.consume()
              val positions = change.historical.map { historical -> historical.position } + change.position
              positions.forEach { position ->
                val current = toPixels(position)
                if (current != previous) {
                  onStrokeMove(start, current)
                  previous = current
                }
              }
            }
          }
        }
    ) {
      version

      val dstSize = IntSize(size.width.toInt(), size.height.toInt())
      drawImage(image = bitmap.asImageBitmap(), dstSize = dstSize, filterQuality = FilterQuality.None)
      previousFrameBitmap?.let { previous ->
        drawImage(image = previous.asImageBitmap(), dstSize = dstSize, alpha = 0.25f, filterQuality = FilterQuality.None)
      }
    }
  }

  @Composable
  private fun BuildTools() {
    BuildChips {
      Tool.entries.forEach { entry ->
        GigglegridChip(text = getString(entry.nameId), selected = entry == tool, onClick = { tool = entry })
      }
    }

    if (tool == Tool.Brush || tool == Tool.Eraser) {
      BuildSlider(getString(R.string.gigglegrid_oekaki_size, size), size, 1..OekakiDrawing.MAX_BRUSH_SIZE) { size = it }
    }

    if (tool != Tool.Fill && tool != Tool.Move) {
      BuildSlider(
        text = getString(R.string.gigglegrid_oekaki_stabilizer, stabilizerStrength),
        value = stabilizerStrength,
        range = 1..OekakiLineStabilizer.MAX_STRENGTH,
        onValueChange = { stabilizerStrength = it }
      )
    }

    BuildChips {
      if (tool == Tool.Brush || tool == Tool.Eraser) {
        GigglegridChip(
          text = getString(R.string.gigglegrid_oekaki_round_brush),
          selected = roundBrush,
          onClick = { roundBrush = !roundBrush }
        )
      }

      if (tool == Tool.Brush || tool == Tool.Fill) {
        GigglegridChip(
          text = getString(R.string.gigglegrid_oekaki_halftone),
          selected = halftone,
          onClick = { halftone = !halftone }
        )
      }
    }

    if (halftone && (tool == Tool.Brush || tool == Tool.Fill)) {
      BuildSlider(getString(R.string.gigglegrid_oekaki_tone, tone), tone, 0..OekakiDrawing.SOLID_TONE) { tone = it }
    }
  }

  @Composable
  private fun BuildColors() {
    BuildChips {
      PALETTE.forEach { paletteColor ->
        Box(
          modifier = Modifier
            .size(28.dp)
            .background(Color(paletteColor))
            .border(
              width = if (paletteColor == color) 3.dp else 1.dp,
              color = if (paletteColor == color) LocalChanTheme.current.accentColorCompose else Color.Gray
            )
            .kurobaClickable(bounded = true, onClick = { color = paletteColor })
        )
      }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(modifier = Modifier.size(36.dp).background(Color(color)).border(1.dp, Color.Gray))

      Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
        repeat(3) { index ->
          val max = if (index == 0) 359f else 1f

          KurobaComposeSlider(
            modifier = Modifier.height(28.dp),
            value = hsv[index] / max,
            onValueChange = { value ->
              hsv = hsv.copyOf().also { values -> values[index] = value * max }
              color = android.graphics.Color.HSVToColor(hsv)
            }
          )
        }
      }
    }
  }

  @Composable
  private fun BuildLayers() {
    BuildChips {
      repeat(OekakiDrawing.LAYERS_COUNT) { layer ->
        val name = if (layer == 0) getString(R.string.gigglegrid_oekaki_background) else getString(R.string.gigglegrid_oekaki_layer, layer)
        GigglegridChip(
          text = name,
          selected = drawing.currentLayer == layer,
          onClick = { edit { currentLayer = layer } }
        )
      }

      GigglegridChip(
        text = getString(
          if (drawing.isLayerVisible(drawing.currentLayer)) R.string.gigglegrid_oekaki_hide_layer else R.string.gigglegrid_oekaki_show_layer
        ),
        onClick = { edit { toggleLayer(currentLayer) } }
      )
      GigglegridChip(
        text = getString(R.string.gigglegrid_oekaki_line_boil),
        selected = drawing.hasLineBoil(drawing.currentLayer),
        onClick = { edit { toggleLineBoil(currentLayer) } }
      )
    }

    val opacity = drawing.layerOpacity(drawing.currentLayer)
    BuildSlider(getString(R.string.gigglegrid_oekaki_opacity, opacity), opacity, 0..OekakiDrawing.MAX_OPACITY) { newOpacity ->
      if (newOpacity != drawing.layerOpacity(drawing.currentLayer)) {
        edit { setLayerOpacity(currentLayer, newOpacity) }
      }
    }
  }

  @Composable
  private fun BuildFrames() {
    BuildChips {
      GigglegridChip(text = "<", onClick = { edit { selectFrame(currentFrame - 1) } })
      GigglegridChip(
        text = getString(R.string.gigglegrid_oekaki_frame, drawing.currentFrame + 1, drawing.framesCount),
        onClick = { edit { selectFrame((currentFrame + 1) % framesCount) } }
      )
      GigglegridChip(text = ">", onClick = { edit { selectFrame(currentFrame + 1) } })
      GigglegridChip(text = getString(R.string.gigglegrid_oekaki_new_frame), onClick = { edit { addFrame(copyCurrent = false) } })
      GigglegridChip(text = getString(R.string.gigglegrid_oekaki_copy_frame), onClick = { edit { addFrame(copyCurrent = true) } })

      if (drawing.framesCount > 1) {
        GigglegridChip(text = getString(R.string.gigglegrid_oekaki_delete_frame), onClick = { edit { deleteFrame() } })
        GigglegridChip(
          text = getString(R.string.gigglegrid_oekaki_show_previous_frame),
          selected = showPreviousFrame,
          onClick = {
            showPreviousFrame = !showPreviousFrame
            edit { }
          }
        )
        GigglegridChip(
          text = getString(if (isPlaying) R.string.gigglegrid_stop else R.string.gigglegrid_voice_play),
          selected = isPlaying,
          onClick = { togglePlaying() }
        )
      }
    }

    if (drawing.framesCount > 1) {
      BuildSlider(getString(R.string.gigglegrid_oekaki_fps, fps), fps, 1..OekakiDrawing.MAX_FPS) { fps = it }
    }
  }

  @Composable
  private fun BuildSizes() {
    BuildChips {
      CANVAS_SIZES.forEach { canvasSize ->
        GigglegridChip(
          text = "${canvasSize.width}x${canvasSize.height}",
          selected = drawing.width == canvasSize.width && drawing.height == canvasSize.height,
          onClick = { changeSize(canvasSize) }
        )
      }
    }
  }

  @Composable
  private fun BuildChips(content: @Composable () -> Unit) {
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
      content()
    }
    Spacer(modifier = Modifier.height(6.dp))
  }

  @Composable
  private fun BuildSlider(text: String, value: Int, range: IntRange, onValueChange: (Int) -> Unit) {
    KurobaComposeText(text = text, fontSize = 12.ktu)
    KurobaComposeSlider(
      modifier = Modifier.height(32.dp),
      value = (value - range.first).toFloat() / (range.last - range.first),
      onValueChange = { newValue -> onValueChange(range.first + (newValue * (range.last - range.first)).roundToInt()) }
    )
  }

  private enum class Tool(val nameId: Int) {
    Pencil(R.string.gigglegrid_oekaki_pencil),
    Brush(R.string.gigglegrid_oekaki_brush),
    Eraser(R.string.gigglegrid_oekaki_eraser),
    Fill(R.string.gigglegrid_oekaki_fill),
    Move(R.string.gigglegrid_oekaki_move)
  }

  companion object {
    // The site makes the drawings bigger too
    private const val EXPORT_SCALE = 2
    private const val STILL_IMAGE_DELAY = 22
    private const val MAX_CANVAS_HEIGHT_PART = 0.55f
    private val CANVAS_SIZES = listOf(IntSize(320, 200), IntSize(320, 240), IntSize(240, 240))

    private val PALETTE = listOf(
      0xFF000000, 0xFF555555, 0xFFAAAAAA, 0xFFFFFFFF, 0xFF7F1D1D, 0xFFDC2626, 0xFFF97316, 0xFFFACC15, 0xFF854D0E,
      0xFFFCD9BD, 0xFF166534, 0xFF22C55E, 0xFF0E7490, 0xFF38BDF8, 0xFF1D4ED8, 0xFF7C3AED, 0xFFDB2777, 0xFFF9A8D4
    ).map { color -> color.toInt() }

    internal fun createGifFrames(drawing: OekakiDrawing, fps: Int): List<GifEncoder.Frame> {
      return (0 until drawing.framesCount).flatMap { frame ->
        if (!drawing.hasLineBoilInFrame(frame)) {
          return@flatMap listOf(GifEncoder.Frame(delayOf(fps)) { drawing.compose(frame) })
        }

        val delay = if (drawing.framesCount == 1) STILL_IMAGE_DELAY else delayOf(fps * OekakiLineBoil.PHASES_COUNT)
        return@flatMap List(OekakiLineBoil.PHASES_COUNT) { phase -> GifEncoder.Frame(delay) { drawing.compose(frame, phase) } }
      }
    }

    // Browsers show faster frames much slower
    private fun delayOf(fps: Int): Int = (100f / fps).roundToInt().coerceAtLeast(2)

    private fun createBitmap(drawing: OekakiDrawing): Bitmap {
      return Bitmap.createBitmap(drawing.width, drawing.height, Bitmap.Config.ARGB_8888)
        .also { bitmap -> bitmap.eraseColor(OekakiDrawing.WHITE) }
    }
  }
}
