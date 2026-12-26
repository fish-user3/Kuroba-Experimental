package com.github.k1rakishou.chan.features.gigglegrid.voicechat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityListener
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridVoiceChatRoom
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridChip
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogButtons
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.Job

/**
 * A voice chat of a thread. The user only listens after joining. The microphone is only used between turning it on and
 * off (only while the button is held if the room or the user wants that), closing the window or leaving the app ends
 * everything.
 * */
class VoiceChatController(
  context: Context,
  private val features: GigglegridFeatures,
  private val threadDescriptor: ChanDescriptor.ThreadDescriptor,
  private val solveCaptcha: (onFinished: (Boolean) -> Unit) -> Unit,
  private val openSitePage: () -> Unit
) : GigglegridDialogController(context) {
  private var status by mutableStateOf(Status.Left)
  private var message by mutableStateOf<String?>(null)
  private var room by mutableStateOf<GigglegridVoiceChatRoom?>(null)
  private var ticket by mutableStateOf<GigglegridVoiceChatRoom.Ticket?>(null)
  private var soundOn by mutableStateOf(true)
  private var microphoneOn by mutableStateOf(false)
  private var pushToTalk by mutableStateOf(false)
  private var isTalkHeld by mutableStateOf(false)
  private var mutedByServer by mutableStateOf(false)

  private var connection: VoiceChatConnection? = null
  private var joinJob: Job? = null
  private var playJob: Job? = null
  private var captureJob: Job? = null

  override val title: String = getString(R.string.gigglegrid_voice_chat)
  override val closableByClickingOutside = mutableStateOf(false)

  private val visibilityListener = ApplicationVisibilityListener { visibility ->
    if (visibility.isInBackground() && status != Status.Left) {
      leave(getString(R.string.gigglegrid_vc_left_in_background))
    }
  }

  override fun onCreate() {
    super.onCreate()
    applicationVisibilityManager.addListener(visibilityListener)
  }

  override fun onDestroy() {
    super.onDestroy()
    applicationVisibilityManager.removeListener(visibilityListener)
    leave(null)
  }

  private fun join(canSolveCaptcha: Boolean = true) {
    if (status != Status.Left) {
      return
    }

    status = Status.Connecting
    message = null

    joinJob = launchCatching(onError = { error ->
      leave(error.errorMessageOrClassName())

      if (canSolveCaptcha && error is GigglegridPostingClient.ApiException && error.isPassRequired) {
        solveCaptcha { success -> if (success) join(canSolveCaptcha = false) }
      }
    }) {
      val newTicket = features.joinVoiceChat(threadDescriptor)
      val mixer = VoiceChatMixer()
      val newConnection = VoiceChatConnection(onFrame = { frame -> mixer.add(frame) })

      ticket = newTicket
      room = newTicket.room
      pushToTalk = newTicket.room.pushToTalk
      connection = newConnection
      newConnection.open(features, newTicket)
      playJob = launchCatching(onError = { error -> leave(error.errorMessageOrClassName()) }) {
        VoiceChatAudio.play(mixer, isSoundOn = { soundOn })
      }

      newConnection.events.collect { event ->
        if (connection === newConnection) {
          onEvent(event)
        }
      }
    }
  }

  private fun onEvent(event: VoiceChatConnection.Event) {
    when (event) {
      VoiceChatConnection.Event.Opened -> status = Status.Joined
      is VoiceChatConnection.Event.RoomChanged -> {
        room = event.room
        if (event.room.pushToTalk) {
          changePushToTalk(true)
        }
        event.room.participants.firstOrNull { participant -> participant.peerId == ticket?.peerId }
          ?.let { me -> changeMutedByServer(me.isServerMuted) }
      }
      is VoiceChatConnection.Event.Speaking -> room = room?.let { oldRoom ->
        oldRoom.copy(
          participants = oldRoom.participants.map { participant ->
            if (participant.peerId == event.peerId) participant.copy(isSpeaking = event.isSpeaking) else participant
          }
        )
      }
      is VoiceChatConnection.Event.PushToTalkChanged -> {
        room = room?.copy(pushToTalk = event.pushToTalk)
        if (event.pushToTalk) {
          changePushToTalk(true)
        }
      }
      VoiceChatConnection.Event.ForcedToListen -> {
        microphoneOn = false
        isTalkHeld = false
        updateCapture()
        message = getString(R.string.gigglegrid_vc_forced_to_listen)
      }
      is VoiceChatConnection.Event.MutedByServer -> changeMutedByServer(event.muted)
      is VoiceChatConnection.Event.Kicked -> leave(event.reason.ifEmpty { getString(R.string.gigglegrid_vc_kicked) })
      is VoiceChatConnection.Event.Ended -> leave(event.reason.ifEmpty { getString(R.string.gigglegrid_vc_ended) })
      is VoiceChatConnection.Event.Closed -> {
        event.error?.let { error -> Logger.error(TAG) { "Voice chat connection error: ${error.errorMessageOrClassName()}" } }
        leave(getString(R.string.gigglegrid_vc_connection_lost))
      }
    }
  }

  private fun leave(newMessage: String?) {
    status = Status.Left
    message = newMessage
    microphoneOn = false
    mutedByServer = false
    isTalkHeld = false
    updateCapture()

    connection?.close()
    connection = null
    ticket = null
    room = null

    playJob?.cancel()
    playJob = null
    joinJob?.cancel()
    joinJob = null
  }

  private fun turnMicrophoneOn() {
    val currentConnection = connection ?: return

    launchCatching {
      if (!requestMicrophonePermission() || connection !== currentConnection) {
        return@launchCatching
      }

      currentConnection.setListenOnly(false)
      currentConnection.setMuted(false)
      message = null
      microphoneOn = true
      updateCapture()
    }
  }

  private fun turnMicrophoneOff() {
    microphoneOn = false
    isTalkHeld = false
    updateCapture()
    connection?.setMuted(true)
    connection?.setListenOnly(true)
  }

  private fun toggleSound() {
    soundOn = !soundOn
    if (!soundOn && microphoneOn) {
      // The same as on the site: those who don't hear anybody shouldn't speak
      turnMicrophoneOff()
    }
  }

  private fun changePushToTalk(enabled: Boolean) {
    if (enabled == pushToTalk) {
      return
    }

    pushToTalk = enabled
    isTalkHeld = false
    updateCapture()
  }

  private fun changeMutedByServer(muted: Boolean) {
    if (muted == mutedByServer) {
      return
    }

    mutedByServer = muted

    if (muted && microphoneOn) {
      // Only the user decides when the microphone is on again
      turnMicrophoneOff()
    }
  }

  private fun updateCapture() {
    captureJob?.cancel()
    captureJob = null

    val currentConnection = connection
    val canSpeak = status == Status.Joined && microphoneOn && !mutedByServer && (!pushToTalk || isTalkHeld)
    if (!canSpeak || currentConnection == null) {
      return
    }

    captureJob = launchCatching(onError = { error ->
      turnMicrophoneOff()
      showError(error)
    }) {
      VoiceChatAudio.capture(pushToTalk) { samples -> currentConnection.sendVoice(samples) }
    }
  }

  private fun moderate(moderation: GigglegridVoiceChatRoom.Moderation) {
    launchCatching { features.moderateVoiceChat(threadDescriptor, moderation) }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val chanTheme = LocalChanTheme.current
    val currentRoom = room

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(weight = 1f, fill = false)
        .verticalScroll(rememberScrollState())
        .padding(4.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      if (!currentRoom?.title.isNullOrEmpty()) {
        KurobaComposeText(text = currentRoom?.title.orEmpty(), fontWeight = FontWeight.SemiBold)
      }

      KurobaComposeText(text = statusText(currentRoom), fontSize = 12.ktu)
      message?.let { text -> KurobaComposeText(text = text, color = chanTheme.errorColorCompose, fontSize = 12.ktu) }

      if (mutedByServer) {
        KurobaComposeText(
          text = getString(R.string.gigglegrid_vc_muted_by_host),
          color = chanTheme.errorColorCompose,
          fontSize = 12.ktu
        )
      }

      if (!microphoneOn) {
        KurobaComposeText(
          text = getString(R.string.gigglegrid_vc_recorded),
          color = chanTheme.textColorSecondaryCompose,
          fontSize = 12.ktu
        )
      }

      currentRoom?.participants?.forEach { participant -> BuildParticipant(participant) }

      if (status == Status.Joined && ticket?.isHost == true && currentRoom != null) {
        BuildHostControls(currentRoom)
      }
    }

    if (status == Status.Joined) {
      BuildVoiceControls(currentRoom)
    }

    GigglegridDialogButtons {
      KurobaComposeTextBarButton(
        text = getString(R.string.gigglegrid_open_site_page),
        onClick = {
          pop()
          openSitePage()
        }
      )

      if (status == Status.Left) {
        KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_vc_join), onClick = { join() })
      } else {
        KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_vc_leave), onClick = { leave(null) })
      }
    }
  }

  private fun statusText(room: GigglegridVoiceChatRoom?): String {
    val text = when (status) {
      Status.Left -> getString(R.string.gigglegrid_vc_left)
      Status.Connecting -> getString(R.string.gigglegrid_vc_connecting)
      Status.Joined -> getString(R.string.gigglegrid_vc_live)
    }

    return buildList {
      add(text)
      if (room != null) {
        add("${room.participants.size}/${room.maxParticipants}")
        if (room.pushToTalk) {
          add(getString(R.string.gigglegrid_vc_push_to_talk))
        }
        if (room.isLocked) {
          add(getString(R.string.gigglegrid_vc_locked))
        }
      }
    }.joinToString(separator = " \u00B7 ")
  }

  @Composable
  private fun BuildVoiceControls(room: GigglegridVoiceChatRoom?) {
    val chanTheme = LocalChanTheme.current

    if (microphoneOn && pushToTalk && !mutedByServer) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 6.dp)
          .background(if (isTalkHeld) chanTheme.accentColorCompose else chanTheme.backColorSecondaryCompose)
          .pointerInput(Unit) {
            awaitEachGesture {
              awaitFirstDown().consume()
              isTalkHeld = true
              updateCapture()

              try {
                waitForUpOrCancellation()
              } finally {
                // Also when the button disappears while it's held
                isTalkHeld = false
                updateCapture()
              }
            }
          }
          .padding(20.dp),
        contentAlignment = Alignment.Center
      ) {
        KurobaComposeText(text = getString(R.string.gigglegrid_vc_hold_to_talk))
      }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      GigglegridChip(
        text = getString(if (microphoneOn) R.string.gigglegrid_vc_mic_off else R.string.gigglegrid_vc_mic_on),
        selected = microphoneOn,
        enabled = soundOn || microphoneOn,
        onClick = { if (microphoneOn) turnMicrophoneOff() else turnMicrophoneOn() }
      )
      GigglegridChip(
        text = getString(if (soundOn) R.string.gigglegrid_vc_sound_on else R.string.gigglegrid_vc_sound_off),
        selected = soundOn,
        onClick = { toggleSound() }
      )
      GigglegridChip(
        text = getString(R.string.gigglegrid_vc_push_to_talk),
        selected = pushToTalk,
        // The room may require it
        enabled = room?.pushToTalk != true,
        onClick = { changePushToTalk(!pushToTalk) }
      )
    }
  }

  @Composable
  private fun BuildParticipant(participant: GigglegridVoiceChatRoom.Participant) {
    val chanTheme = LocalChanTheme.current
    val isMe = participant.peerId == ticket?.peerId
    val name = if (isMe) getString(R.string.gigglegrid_vc_you, participant.handle) else participant.handle
    val marks = listOfNotNull(
      getString(R.string.gigglegrid_vc_host).takeIf { participant.isHost },
      getString(R.string.gigglegrid_vc_listens).takeIf { participant.isListener },
      getString(R.string.gigglegrid_vc_muted).takeIf { !participant.isListener && (participant.isMuted || participant.isServerMuted) }
    )

    Column(modifier = Modifier.fillMaxWidth()) {
      KurobaComposeText(
        text = (listOf(name) + marks).joinToString(separator = " \u00B7 "),
        color = if (participant.isSpeaking) chanTheme.accentColorCompose else null,
        fontWeight = if (participant.isSpeaking) FontWeight.SemiBold else null
      )

      if (ticket?.isHost == true && !isMe && !participant.isHost) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          val isMuted = participant.isServerMuted
          GigglegridChip(
            text = getString(if (isMuted) R.string.gigglegrid_vc_unmute else R.string.gigglegrid_vc_mute),
            onClick = { moderate(GigglegridVoiceChatRoom.Moderation.Mute(participant.peerId, !isMuted)) }
          )
          if (!participant.isListener) {
            GigglegridChip(
              text = getString(R.string.gigglegrid_vc_only_listen),
              onClick = { moderate(GigglegridVoiceChatRoom.Moderation.ForceListening(participant.peerId)) }
            )
          }
          GigglegridChip(
            text = getString(R.string.gigglegrid_vc_kick),
            onClick = { moderate(GigglegridVoiceChatRoom.Moderation.Kick(participant.peerId)) }
          )
        }
      }
    }
  }

  @Composable
  private fun BuildHostControls(room: GigglegridVoiceChatRoom) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      GigglegridChip(
        text = getString(if (room.isLocked) R.string.gigglegrid_vc_unlock else R.string.gigglegrid_vc_lock),
        onClick = { moderate(GigglegridVoiceChatRoom.Moderation.Lock(!room.isLocked)) }
      )
      GigglegridChip(
        text = getString(R.string.gigglegrid_vc_push_to_talk),
        selected = room.pushToTalk,
        onClick = { moderate(GigglegridVoiceChatRoom.Moderation.SetPushToTalk(!room.pushToTalk)) }
      )
      GigglegridChip(
        text = getString(R.string.gigglegrid_vc_end),
        onClick = { moderate(GigglegridVoiceChatRoom.Moderation.End) }
      )
    }
  }

  private enum class Status {
    Left,
    Connecting,
    Joined
  }

  companion object {
    private const val TAG = "VoiceChatController"
  }
}
