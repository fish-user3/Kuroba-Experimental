package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridAccounts
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeCheckbox
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextField
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.ui.controller.CaptchaContainerController
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import java.io.IOException

/**
 * Log in, sign up, change the password and log out.
 * */
class GigglegridAccountController(
  context: Context,
  private val siteDescriptor: SiteDescriptor,
  private val accounts: GigglegridAccounts,
  private val isConnectionSecure: Boolean
) : GigglegridDialogController(context) {
  private var state by mutableStateOf<GigglegridAccounts.State?>(null)
  private var approvalRequired by mutableStateOf(false)
  private var action by mutableStateOf(GigglegridAccounts.Action.LogIn)
  private var username by mutableStateOf("")
  private var password by mutableStateOf("")
  private var newPassword by mutableStateOf("")
  private var showPassword by mutableStateOf(false)
  private var changingPassword by mutableStateOf(false)
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)

  override val title: String = getString(R.string.gigglegrid_account, siteDescriptor.siteName)

  // The password would have to be typed again
  override val closableByClickingOutside = mutableStateOf(false)

  override fun onCreate() {
    super.onCreate()
    load()
  }

  override fun onDestroy() {
    super.onDestroy()
    accounts.forgetCaptcha()
  }

  private fun load() = request {
    if (!isConnectionSecure) {
      // The domain can be changed in the settings, passwords must not be sent without encryption
      throw IOException(getString(R.string.gigglegrid_account_not_secure))
    }

    approvalRequired = accounts.isApprovalRequired()
    accounts.state()
  }

  private fun submit(canSolveCaptcha: Boolean = true) {
    val currentAction = action
    val currentUsername = username
    val currentPassword = password

    if (currentAction == GigglegridAccounts.Action.SignUp) {
      if (!GigglegridAccounts.isUsernameValid(currentUsername)) {
        error = getString(R.string.gigglegrid_account_bad_username)
        return
      }
      if (!checkNewPassword(currentPassword)) {
        return
      }
    }

    request(
      onPassRequired = {
        if (canSolveCaptcha) {
          solveCaptcha { submit(canSolveCaptcha = false) }
        }
      }
    ) {
      if (canSolveCaptcha && accounts.isCaptchaRequired(currentAction)) {
        solveCaptcha { submit(canSolveCaptcha = false) }
        return@request state
      }

      when (currentAction) {
        GigglegridAccounts.Action.LogIn -> accounts.logIn(currentUsername, currentPassword)
        GigglegridAccounts.Action.SignUp -> accounts.signUp(currentUsername, currentPassword)
      }
        .also { forgetPasswords() }
    }
  }

  private fun changePassword() {
    if (!checkNewPassword(newPassword)) {
      return
    }

    request {
      accounts.changePassword(password, newPassword).also {
        forgetPasswords()
        changingPassword = false
        showToast(R.string.gigglegrid_account_password_changed)
      }
    }
  }

  private fun checkNewPassword(value: String): Boolean {
    if (GigglegridAccounts.isNewPasswordValid(value)) {
      return true
    }

    error = getString(R.string.gigglegrid_account_bad_password, GigglegridAccounts.MIN_PASSWORD_LENGTH)
    return false
  }

  private fun logOut() = request {
    accounts.logOut().also {
      forgetPasswords()
      changingPassword = false
    }
  }

  private fun forgetPasswords() {
    password = ""
    newPassword = ""
    showPassword = false
  }

  private fun request(onPassRequired: () -> Unit = {}, block: suspend () -> GigglegridAccounts.State?) {
    if (isLoading) {
      return
    }

    isLoading = true
    error = null

    launchCatching(onError = { throwable ->
      isLoading = false
      // The name of the exception means nothing to the user
      error = (throwable as? GigglegridPostingClient.ApiException)?.message ?: throwable.errorMessageOrClassName()

      if (throwable is GigglegridPostingClient.ApiException && throwable.isPassRequired) {
        onPassRequired()
      }
    }) {
      val newState = block()
      isLoading = false
      state = newState
      if (newState == null) {
        error = getString(R.string.gigglegrid_account_done_not_loaded)
      }
    }
  }

  private fun solveCaptcha(onSolved: () -> Unit) {
    // The site only needs to know what the captcha is for, not the board
    val chanDescriptor = ChanDescriptor.CatalogDescriptor.create(BoardDescriptor.create(siteDescriptor, ANY_BOARD_CODE))
    val controller = CaptchaContainerController(context = context, chanDescriptor = chanDescriptor) { result ->
      when (result) {
        is CaptchaContainerController.AuthenticationResult.Success -> onSolved()
        is CaptchaContainerController.AuthenticationResult.Failure -> showError(result.throwable)
      }
    }

    presentController(controller)
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val currentState = state
    if (currentState == null) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { load() }
      )
      return
    }

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(weight = 1f, fill = false)
        .verticalScroll(rememberScrollState())
    ) {
      val accountName = currentState.username
      if (accountName == null) {
        BuildLoginForm(currentState)
      } else {
        BuildAccount(accountName, currentState.mustChangePassword)
      }

      error?.let { message -> BuildNote(message, isError = true) }
    }

    GigglegridDialogButtons {
      if (currentState.username == null) {
        KurobaComposeTextBarButton(
          enabled = !isLoading && username.isNotBlank() && password.isNotEmpty(),
          text = getString(action.nameId()),
          onClick = { submit() }
        )
      } else {
        BuildAccountButtons(currentState.mustChangePassword)
      }
    }
  }

  @Composable
  private fun BuildAccountButtons(mustChangePassword: Boolean) {
    KurobaComposeTextBarButton(
      enabled = !isLoading,
      text = getString(R.string.gigglegrid_account_log_out),
      onClick = { logOut() }
    )

    if (changingPassword || mustChangePassword) {
      KurobaComposeTextBarButton(
        enabled = !isLoading && password.isNotEmpty() && newPassword.isNotEmpty(),
        text = getString(R.string.save),
        onClick = { changePassword() }
      )
    } else {
      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_account_change_password),
        onClick = { changingPassword = true }
      )
    }
  }

  @Composable
  private fun BuildLoginForm(currentState: GigglegridAccounts.State) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(4.dp)) {
      GigglegridAccounts.Action.entries.forEach { entry ->
        GigglegridChip(
          text = getString(entry.nameId()),
          selected = entry == action,
          enabled = !isLoading,
          onClick = {
            action = entry
            error = null
          }
        )
      }
    }

    currentState.request?.let { request ->
      BuildNote(
        when {
          request.isPending -> getString(R.string.gigglegrid_account_request_pending, request.username)
          request.staffNote.isEmpty() -> getString(R.string.gigglegrid_account_request_denied, request.username)
          else -> getString(R.string.gigglegrid_account_request_denied_note, request.username, request.staffNote)
        }
      )
    }

    if (action == GigglegridAccounts.Action.SignUp && approvalRequired) {
      BuildNote(getString(R.string.gigglegrid_account_approval_required))
    }

    GigglegridTextField(
      value = username,
      label = getString(R.string.gigglegrid_account_username),
      maxLength = GigglegridAccounts.MAX_USERNAME_LENGTH,
      onValueChange = { username = it }
    )
    BuildPasswordField(R.string.gigglegrid_account_password, password) { password = it }
    BuildShowPassword()
  }

  @Composable
  private fun BuildAccount(accountName: String, mustChangePassword: Boolean) {
    KurobaComposeText(
      modifier = Modifier.padding(4.dp),
      text = getString(R.string.gigglegrid_account_logged_in, accountName)
    )

    if (mustChangePassword) {
      BuildNote(getString(R.string.gigglegrid_account_must_change_password))
    }

    if (changingPassword || mustChangePassword) {
      BuildPasswordField(R.string.gigglegrid_account_current_password, password) { password = it }
      BuildPasswordField(R.string.gigglegrid_account_new_password, newPassword) { newPassword = it }
      BuildShowPassword()
    }
  }

  @Composable
  private fun BuildShowPassword() {
    KurobaComposeCheckbox(
      currentlyChecked = showPassword,
      onCheckChanged = { showPassword = it },
      text = getString(R.string.gigglegrid_account_show_password)
    )
  }

  @Composable
  private fun BuildPasswordField(labelId: Int, value: String, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
      KurobaComposeText(
        text = getString(labelId),
        color = LocalChanTheme.current.textColorSecondaryCompose,
        fontSize = 12.ktu
      )
      KurobaComposeTextField(
        modifier = Modifier.fillMaxWidth(),
        value = value,
        singleLine = true,
        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
        // So that the keyboard doesn't remember it
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        onValueChange = { newValue -> onValueChange(newValue.take(GigglegridAccounts.MAX_PASSWORD_LENGTH)) }
      )
      Spacer(modifier = Modifier.height(8.dp))
    }
  }

  @Composable
  private fun BuildNote(text: String, isError: Boolean = false) {
    val chanTheme = LocalChanTheme.current

    KurobaComposeText(
      modifier = Modifier.padding(4.dp),
      text = text,
      color = if (isError) chanTheme.errorColorCompose else chanTheme.textColorSecondaryCompose,
      fontSize = 12.ktu
    )
  }

  private fun GigglegridAccounts.Action.nameId(): Int {
    return when (this) {
      GigglegridAccounts.Action.LogIn -> R.string.gigglegrid_account_log_in
      GigglegridAccounts.Action.SignUp -> R.string.gigglegrid_account_sign_up
    }
  }

  companion object {
    private const val ANY_BOARD_CODE = "chud"
  }
}
