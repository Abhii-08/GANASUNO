package com.abhi.ganasuno.ui

import android.content.res.ColorStateList
import android.text.InputType
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.lifecycleScope
import com.abhi.ganasuno.R
import com.abhi.ganasuno.data.AccountMessage
import com.abhi.ganasuno.data.ProfileAccounts
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ProfileUi(
    private val activity: AppCompatActivity,
    private val accounts: ProfileAccounts?,
    private val accountTools: () -> Unit,
    private val subscriptions: () -> Unit,
    private val usernameChanged: () -> Unit,
    private val editFavouriteArtists: () -> Unit,
    private val accountVerified: () -> Unit,
) {
    private enum class Screen(val title: String) {
        PROFILE("Profile"),
        LOGIN("Log in"),
        SIGNUP("Create account"),
        RESET("Forgot password"),
        VERIFY("Email verification"),
        EDIT("Edit Username"),
        DELETE("Delete account"),
    }

    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(16), dp(24), dp(20))
    }
    private val content = ScrollView(activity).apply {
        isFillViewport = true
        addView(panel)
    }
    private val dialog = MaterialAlertDialogBuilder(activity)
        .setBackground(GlassFeatureStyle.dialog(activity))
        .setView(content)
        .setNegativeButton("Close", null)
        .create()
    private lateinit var status: TextView
    private var screen = Screen.PROFILE
    private var busy = false
    private var submittedEmail = ""
    private var displayedUid: String? = null
    private val accountListener = FirebaseAuth.AuthStateListener {
        if (dialog.isShowing && !busy && displayedUid != accounts?.user?.uid) render(Screen.PROFILE)
    }

    fun dismiss() = dialog.dismiss()

    fun show() {
        render(Screen.PROFILE)
        dialog.onBackPressedDispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (busy) return
                when (screen) {
                    Screen.PROFILE -> dialog.dismiss()
                    Screen.RESET -> render(Screen.LOGIN)
                    else -> render(Screen.PROFILE)
                }
            }
        })
        dialog.setOnDismissListener {
            accounts?.auth?.removeAuthStateListener(accountListener)
            submittedEmail = ""
            panel.removeAllViews()
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        accounts?.auth?.addAuthStateListener(accountListener)
    }

    private fun render(next: Screen, message: String? = null) {
        val user = accounts?.user
        if (displayedUid != user?.uid) submittedEmail = ""
        displayedUid = user?.uid
        dialog.setTitle(next.title)
        if (next != Screen.EDIT && screen == Screen.EDIT) {
            dialog.window?.let { WindowInsetsControllerCompat(it, content).hide(WindowInsetsCompat.Type.ime()) }
        }
        screen = next
        panel.removeAllViews()
        content.scrollTo(0, 0)
        status = label("").apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        when (next) {
            Screen.PROFILE -> renderProfile(user)
            Screen.LOGIN, Screen.SIGNUP, Screen.RESET -> renderGuestForm(next)
            Screen.VERIFY -> if (user != null) renderVerification(user) else renderProfile(null)
            Screen.EDIT -> if (user != null) renderEdit(user) else renderProfile(null)
            Screen.DELETE -> if (user != null) renderDeletion(user) else renderProfile(null)
        }
        if (message != null) report(message)
    }

    private fun renderProfile(user: FirebaseUser?) {
        avatar(user?.displayName)
        label(if (user == null) "Guest" else user.displayName?.takeIf { it.isNotBlank() } ?: "Signed in", true)
            .gravity = Gravity.CENTER
        if (user == null) {
            label("Your library is available on this device.").gravity = Gravity.CENTER
            button("Log in", true) { render(Screen.LOGIN) }
            button("Create account") { render(Screen.SIGNUP) }
            button("Continue as Guest") { dialog.dismiss() }
        } else {
            user.email?.let { label(it).gravity = Gravity.CENTER }
            if (user.email != null) {
                label(if (user.isEmailVerified) "Email verified" else "Email verification pending")
                    .gravity = Gravity.CENTER
                if (!user.isEmailVerified) button("Verify email", true) { render(Screen.VERIFY) }
            }
            button("Edit Username") { render(Screen.EDIT) }
            button("Log out") {
                perform("Signing out…") {
                    val cleared = signOut(user)
                    render(Screen.PROFILE, signedOutMessage("Signed out.", cleared))
                }
            }
            button("Delete account") { render(Screen.DELETE) }
        }
        button(if (user == null) "Choose Favourite Artists" else "Edit Favourite Artists") {
            editFavouriteArtists()
        }
        button("YouTube account tools", action = accountTools)
        button("Artist subscriptions", action = subscriptions)
    }

    private fun renderGuestForm(mode: Screen) {
        val username = if (mode == Screen.SIGNUP) field("Username") else null
        val email = field("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, submittedEmail)
        val password = if (mode == Screen.RESET) null else passwordField()
        val action = if (mode == Screen.RESET) "Request password reset" else mode.title
        button(action, true) submit@{
            val name = username?.let { validatedUsername(it) ?: return@submit }
            val address = validatedEmail(email) ?: return@submit
            val secret = password?.let { validatedPassword(it, mode == Screen.SIGNUP) ?: return@submit }
            submittedEmail = address
            perform("Please wait…") {
                password?.editText?.text?.clear()
                when (mode) {
                    Screen.RESET -> {
                        sendPasswordReset(address)
                        report("If an account can receive a password reset, a link will be sent to that address.")
                    }
                    Screen.LOGIN -> {
                        val account = signIn(address, requireNotNull(secret))
                        val issue = syncProfile(account)
                        render(if (account.isEmailVerified) Screen.PROFILE else Screen.VERIFY, issue)
                    }
                    Screen.SIGNUP -> {
                        val account = register(address, requireNotNull(secret))
                        val usernameIssue = if (completed { updateUsername(account, requireNotNull(name)) }) null
                            else "Set your username in Edit profile when you're ready."
                        val profileIssue = syncProfile(account)
                        val verification = if (completed { sendVerification(account) }) "Verification email sent."
                            else "Your account was created. Use Resend verification email to try sending the link again."
                        render(Screen.VERIFY, listOfNotNull(verification, usernameIssue, profileIssue).joinToString(" "))
                    }
                    else -> Unit
                }
            }
        }
        if (mode != Screen.RESET) {
            button("Sign in with Google") {
                perform("Waiting for Google sign-in…") {
                    val account = signInWithGoogle(activity)
                    render(Screen.PROFILE, syncProfile(account))
                }
            }
        }
        if (mode == Screen.LOGIN) {
            button("Forgot password?") {
                submittedEmail = value(email).trim()
                render(Screen.RESET)
            }
            button("Create account") {
                submittedEmail = value(email).trim()
                render(Screen.SIGNUP)
            }
        }
        button("Continue as Guest") { dialog.dismiss() }
    }

    private fun renderVerification(user: FirebaseUser) {
        user.email?.let { label(it, true) }
        label("Open the verification link in your email, then check your verification status here.")
        button("Check verification status", true) {
            perform("Checking verification…") {
                if (refreshVerification(user)) {
                    val issue = syncProfile(user)
                    render(Screen.PROFILE, issue ?: "Email verified.")
                    accountVerified()
                } else {
                    report("Your email is still unverified. Open the link in your inbox and try again.")
                }
            }
        }
        button("Resend verification email") {
            perform("Sending verification email…") {
                sendVerification(user)
                report("Verification email sent.")
            }
        }
        button("Back to Profile") { render(Screen.PROFILE) }
    }

    private fun renderEdit(user: FirebaseUser) {
        val username = field("Username", initial = user.displayName.orEmpty())
        button("Save Changes", true) save@{
            val name = validatedUsername(username) ?: return@save
            perform("Saving profile…") {
                updateUsername(user, name)
                usernameChanged()
                val issue = syncProfile(user)
                if (issue == null) render(Screen.PROFILE, "Profile saved.")
                else report("Username updated in your sign-in account. $issue")
            }
        }
        button("Cancel") { render(Screen.PROFILE) }
        val input = requireNotNull(username.editText)
        val window = requireNotNull(dialog.window)
        // The dialog was shown on a screen with no text editor.
        window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input.isFocusableInTouchMode = true
        input.requestFocus()
        input.setSelection(input.length())
        WindowInsetsControllerCompat(window, input).show(WindowInsetsCompat.Type.ime())
    }

    private fun renderDeletion(user: FirebaseUser) {
        user.email?.let { label(it, true) }
        label("Permanently remove this sign-in account and its cloud profile. Your library stays on this device. Confirm by signing in again.")
        val providers = user.providerData.map { it.providerId }
        if (EmailAuthProvider.PROVIDER_ID in providers && !user.email.isNullOrBlank()) {
            val password = passwordField()
            button("Delete with password", true) delete@{
                val secret = validatedPassword(password) ?: return@delete
                deleteAccount(user, secret) { password.editText?.text?.clear() }
            }
        }
        if (GoogleAuthProvider.PROVIDER_ID in providers) {
            button("Delete with Google", true) { deleteAccount(user, null) }
        }
        button("Cancel") { render(Screen.PROFILE) }
    }

    private fun deleteAccount(user: FirebaseUser, password: String?, clearInput: () -> Unit = {}) {
        perform("Confirming and deleting account…") {
            clearInput()
            val cleared = delete(user, activity, password)
            render(Screen.PROFILE, signedOutMessage("Sign-in account removed after Firestore confirmed removal of the GANASUNO profile.", cleared))
        }
    }

    private fun perform(working: String, action: suspend ProfileAccounts.() -> Unit) {
        if (busy) return
        val service = accounts
        if (service == null) {
            report("Account services are unavailable. You can continue as a guest.")
            return
        }
        setBusy(true)
        report(working)
        activity.lifecycleScope.launch {
            try {
                service.action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (displayedUid != service.user?.uid) render(Screen.PROFILE)
                report(friendlyMessage(error))
            } finally {
                if (dialog.isShowing && displayedUid != service.user?.uid) render(Screen.PROFILE)
                setBusy(false)
            }
        }
    }

    private suspend fun ProfileAccounts.syncProfile(user: FirebaseUser): String? = try {
        saveProfile(user)
        null
    } catch (error: CancellationException) {
        throw error
    } catch (error: AccountMessage) {
        error.message
    } catch (_: Exception) {
        "Cloud profile could not be saved. Use Edit Username to try again."
    }

    private suspend fun completed(action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    private fun signedOutMessage(message: String, cleared: Boolean): String = if (cleared) message
        else "$message Android couldn't clear its saved sign-in selection."

    private fun friendlyMessage(error: Exception): String = when (error) {
        is AccountMessage -> error.message.orEmpty()
        is GetCredentialCancellationException -> "Google sign-in was cancelled."
        is NoCredentialException -> "No Google account is available. Add one on this device or use email and password."
        is GetCredentialException, is GoogleIdTokenParsingException ->
            "Google sign-in is unavailable right now. Check Google Play services and your connection, or use email and password."
        is FirebaseNetworkException -> "Check your connection and try again."
        is FirebaseTooManyRequestsException -> "Too many attempts. Wait a while and try again."
        is FirebaseAuthWeakPasswordException -> "Choose a stronger password that meets the account password requirements."
        is FirebaseAuthUserCollisionException ->
            "An account may already use this email. Sign in using its original method or request a password reset."
        is FirebaseAuthException -> when (error.errorCode) {
            "ERROR_USER_MISMATCH" -> "Choose the same account that's signed in to GANASUNO."
            "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL", "ERROR_USER_NOT_FOUND", "ERROR_USER_DISABLED" ->
                "Couldn't verify those sign-in details. Check them and try again."
            "ERROR_INVALID_EMAIL" -> "Enter a valid email address."
            "ERROR_REQUIRES_RECENT_LOGIN" -> "Sign in again, then retry this action."
            else -> "Couldn't complete the account action. Try again."
        }
        else -> "Couldn't complete the account action. Try again."
    }

    private fun setBusy(value: Boolean) {
        busy = value
        for (index in 0 until panel.childCount) {
            when (val child = panel.getChildAt(index)) {
                is MaterialButton, is TextInputLayout -> child.isEnabled = !value
            }
        }
        dialog.setCancelable(!value)
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.isEnabled = !value
    }

    private fun report(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
        content.smoothScrollTo(0, 0)
    }

    private fun validatedUsername(input: TextInputLayout): String? = value(input).trim().takeIf {
        it.length in 1..60 && it.none(Char::isISOControl) && PlaylistGreeting.initial(it) != null
    }.also { input.error = if (it == null) "Enter a name with a letter and up to 60 characters." else null }

    private fun validatedEmail(input: TextInputLayout): String? = value(input).trim().takeIf {
        Patterns.EMAIL_ADDRESS.matcher(it).matches()
    }.also { input.error = if (it == null) "Enter a valid email address." else null }

    private fun validatedPassword(input: TextInputLayout, creating: Boolean = false): String? {
        val password = value(input)
        input.error = when {
            password.isEmpty() -> "Enter your password."
            creating && password.length < 8 -> "Use at least 8 characters."
            else -> null
        }
        return password.takeIf { input.error == null }
    }

    private fun value(input: TextInputLayout) = input.editText?.text?.toString().orEmpty()
    private fun dp(value: Int) = GlassFeatureStyle.dp(activity, value)

    private fun avatar(username: String?) {
        val initial = PlaylistGreeting.initial(username)
        val avatar = if (initial == null) {
            ImageView(activity).apply {
                setImageResource(R.drawable.ic_profile)
                setColorFilter(ContextCompat.getColor(activity, R.color.brand_primary))
                setPadding(dp(17), dp(17), dp(17), dp(17))
            }
        } else {
            TextView(activity).apply {
                text = initial
                textSize = 30f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(activity, R.color.brand_primary))
            }
        }
        avatar.background = GlassFeatureStyle.surface(activity, 36)
        avatar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        panel.addView(avatar, LinearLayout.LayoutParams(dp(72), dp(72)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(12)
        })
    }

    private fun label(text: String, important: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = if (important) 22f else 15f
        setTextColor(if (important) GlassFeatureStyle.primary(activity) else GlassFeatureStyle.secondary(activity))
        if (important) ViewCompat.setAccessibilityHeading(this, true)
        panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun button(text: String, primary: Boolean = false, action: () -> Unit) {
        val button = MaterialButton(activity).apply {
            this.text = text
            isAllCaps = false
            minHeight = dp(52)
            cornerRadius = dp(24)
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(
                activity, if (primary) R.color.ice_blue else R.color.glass_surface,
            ))
            setTextColor(ContextCompat.getColor(
                activity, if (primary) R.color.midnight_blue else R.color.primary_white,
            ))
            setOnClickListener { if (!busy) action() }
        }
        panel.addView(button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }

    private fun passwordField() = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD)

    private fun field(
        hint: String,
        type: Int = InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
        initial: String = "",
    ): TextInputLayout {
        val wrapper = TextInputLayout(activity).apply {
            this.hint = hint
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat())
            boxStrokeColor = ContextCompat.getColor(activity, R.color.brand_primary)
            isErrorEnabled = true
            if (type == InputType.TYPE_TEXT_VARIATION_PASSWORD) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        wrapper.addView(TextInputEditText(wrapper.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or type
            setSingleLine(true)
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setText(initial)
        }, LinearLayout.LayoutParams(-1, -2))
        panel.addView(wrapper, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        return wrapper
    }
}
