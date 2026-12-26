package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.google.gson.JsonObject

/**
 * Accounts of the site. The passwords are only sent to the site and never stored, it recognizes the user by the cookies.
 * */
class GigglegridAccounts(private val client: () -> GigglegridPostingClient) {

  suspend fun state(): State {
    val json = client().api("GET", listOf("auth", "me"))
    val account = json.obj("account")
    val request = json.obj("account_request")

    return State(
      // Everybody who has posted something has a "guest" account
      username = account.string("username")?.takeIf { account.string("kind") == "registered" },
      mustChangePassword = account.boolean("must_change_password"),
      request = request?.string("requested_username")?.let { username ->
        Request(
          username = username.take(MAX_USERNAME_LENGTH),
          isPending = request.string("status") == "pending",
          staffNote = request.string("review_note").orEmpty().take(MAX_NOTE_LENGTH)
        )
      }
    )
  }

  suspend fun isApprovalRequired(): Boolean {
    return client().api("GET", listOf("site-config")).obj("accounts").boolean("require_approval")
  }

  /**
   * @return true if a captcha has to be solved first
   * */
  suspend fun isCaptchaRequired(action: Action): Boolean = client().isPassRequiredFor(action.scope)

  suspend fun logIn(username: String, password: String): State {
    send(Action.LogIn, username, password)
    return state()
  }

  /**
   * The account may have to be approved by the staff first, see [State.request]
   * */
  suspend fun signUp(username: String, password: String): State {
    send(Action.SignUp, username, password)
    return state()
  }

  suspend fun changePassword(currentPassword: String, newPassword: String): State {
    val body = JsonObject()
    body.addProperty("current_password", currentPassword)
    body.addProperty("new_password", newPassword)
    client().api("POST", listOf("auth", "change-password"), body = body)

    return state()
  }

  suspend fun logOut(): State {
    client().api("POST", listOf("auth", "logout"))
    return state()
  }

  private suspend fun send(action: Action, username: String, password: String) {
    val body = JsonObject()
    body.addProperty("username", username.trim())
    body.addProperty("password", password)
    client().api("POST", listOf("auth", action.scope), body = body, scope = action.scope)
  }

  enum class Action(val scope: String) {
    LogIn("login"),
    SignUp("register")
  }

  class State(
    val username: String?,
    val mustChangePassword: Boolean,
    val request: Request?
  )

  class Request(val username: String, val isPending: Boolean, val staffNote: String)

  companion object {
    const val MIN_PASSWORD_LENGTH = 10
    const val MAX_PASSWORD_LENGTH = 128
    const val MAX_USERNAME_LENGTH = 32
    private const val MAX_NOTE_LENGTH = 500
    private val USERNAME_REGEX = Regex("[a-zA-Z0-9_-]{3,$MAX_USERNAME_LENGTH}")

    fun isUsernameValid(username: String): Boolean = USERNAME_REGEX.matches(username.trim())
    fun isNewPasswordValid(password: String): Boolean = password.length in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH
  }
}
