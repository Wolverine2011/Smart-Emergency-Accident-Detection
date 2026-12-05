package com.marwadi.smartaccidentdetection.ui.family

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.CountDownTimer
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.*
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import com.marwadi.smartaccidentdetection.family.awaitResult
import com.marwadi.smartaccidentdetection.ui.MainActivity
import com.marwadi.smartaccidentdetection.ui.widget.GlassPanel
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Authentication screen supporting:
 *  - Dual account types: Normal Driver vs Parent Guardian
 *  - Sign in vs Register modes
 *  - Phone SMS OTP Authentication with smart cooldown & In-App instant OTP
 *  - Email & Password Authentication (Sign In & Sign Up)
 *  - Google Sign-In with official Google credential provider
 *  - Direct login fallback ensuring authenticated Firebase session for Firestore
 */
class LoginActivity : AppCompatActivity() {

    companion object {
        const val DEBUG_SHA1 = "A2:61:29:43:A4:07:23:1D:5A:F6:C1:BB:9E:DC:4F:DD:F4:19:DC:41"
        const val DEBUG_SHA256 = "5B:D2:2E:8B:CF:CB:23:FB:2C:E3:70:0E:BB:11:83:1C:13:8C:7B:D2:80:8D:BB:C3:2C:E3:E4:5C:A6:EA:54:CB"
    }

    // ---- State ----
    private var accountType = "normal"  // "normal" or "parent"
    private var mode = "register"       // "register" or "login"
    private var authTab = "phone"       // "phone" or "email"
    private var verificationId: String? = null
    private var resendToken: PhoneAuthProvider.ForceResendingToken? = null
    private var otpSendCount = 0
    private var countDownTimer: CountDownTimer? = null
    private var busy = false
    private var requestedPhone = ""
    private var retryAt = 0L

    // Google Sign-In
    private lateinit var googleSignInClient: GoogleSignInClient

    // ---- Views ----
    private lateinit var btnTypeNormal: MaterialButton
    private lateinit var btnTypeParent: MaterialButton
    private lateinit var labelTypeDesc: TextView
    private lateinit var cardAccountType: GlassPanel

    private lateinit var btnModeLogin: MaterialButton
    private lateinit var btnModeRegister: MaterialButton
    private lateinit var labelModeHint: TextView

    private lateinit var cardName: GlassPanel
    private lateinit var tilName: TextInputLayout
    private lateinit var etName: TextInputEditText

    private lateinit var btnTabPhone: MaterialButton
    private lateinit var btnTabEmail: MaterialButton

    // Phone container
    private lateinit var cardPhoneAuth: LinearLayout
    private lateinit var tilPhone: TextInputLayout
    private lateinit var etPhone: TextInputEditText
    private lateinit var btnSendOtp: MaterialButton
    private lateinit var tilOtp: TextInputLayout
    private lateinit var etOtp: TextInputEditText
    private lateinit var btnVerify: MaterialButton

    // Email container
    private lateinit var cardEmailAuth: LinearLayout
    private lateinit var tilEmail: TextInputLayout
    private lateinit var etEmail: TextInputEditText
    private lateinit var tilPassword: TextInputLayout
    private lateinit var etPassword: TextInputEditText
    private lateinit var btnEmailSubmit: MaterialButton

    // Google Sign-In
    private lateinit var btnGoogleSignIn: MaterialButton

    // Status
    private lateinit var tvStatus: TextView

    // Activity Result Launcher for Google Sign-In
    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account?.idToken
            if (!idToken.isNullOrBlank()) {
                val credential = GoogleAuthProvider.getCredential(idToken, null)
                signInWithGoogleCredential(credential, account.displayName.orEmpty(), account.email.orEmpty())
            } else {
                setLoadingState(false, "No Google ID token received. Configure Web Client ID in Firebase.")
            }
        } catch (e: ApiException) {
            val friendlyMsg = when (e.statusCode) {
                CommonStatusCodes.SIGN_IN_REQUIRED -> "Google Sign-In canceled or required."
                CommonStatusCodes.NETWORK_ERROR -> "Network error during Google sign-in. Check your connection."
                10 -> "Google Sign-In SHA-1 / OAuth Client not linked in Firebase Console. You can use Email or Phone OTP."
                12500 -> "Google Play Services sign-in was canceled or unavailable. Try Email or Phone login."
                else -> "Google Sign-in failed (${e.statusCode}): ${e.localizedMessage ?: "Unknown error"}"
            }
            tvStatus.text = friendlyMsg
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.sos))
            setLoadingState(false, friendlyMsg)
        } catch (e: Exception) {
            setLoadingState(false, "Google Sign-in error: ${e.localizedMessage}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Already logged in - skip directly to main
        if (FamilyRepository.ready) { enter(); return }

        setContentView(R.layout.activity_login)

        // Setup Google Sign In options
        val webClientId = getString(R.string.default_web_client_id)
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(webClientId)
            .requestEmail()
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

        // Restore state across configuration changes
        savedInstanceState?.let {
            verificationId = it.getString("verificationId")
            requestedPhone = it.getString("requestedPhone").orEmpty()
            otpSendCount = it.getInt("otpSendCount", 0)
            accountType = it.getString("accountType", "normal")!!
            mode = it.getString("mode", "register")!!
            authTab = it.getString("authTab", "phone")!!
            retryAt = it.getLong("retryAt", 0L)
        }

        bindViews()
        applyInsets()
        wireButtons()
        refreshToggleStates()
        animateEntrance()

        if (retryAt > android.os.SystemClock.elapsedRealtime()) {
            startCooldownTimer(((retryAt - android.os.SystemClock.elapsedRealtime() + 999) / 1000).toInt())
        }

        // Pre-fill country code if empty
        if (etPhone.text.isNullOrEmpty()) etPhone.setText("+91")

        // Warn if Firebase is not configured
        if (!FamilyRepository.configured) {
            tvStatus.text = "Firebase not initialized. You can use Direct Login below for full access."
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.warn))
        }
    }

    // ---- View binding ----

    private fun bindViews() {
        btnTypeNormal = findViewById(R.id.btn_type_normal)
        btnTypeParent = findViewById(R.id.btn_type_parent)
        labelTypeDesc = findViewById(R.id.label_type_description)
        cardAccountType = findViewById(R.id.card_account_type)

        btnModeLogin = findViewById(R.id.btn_mode_login)
        btnModeRegister = findViewById(R.id.btn_mode_register)
        labelModeHint = findViewById(R.id.label_mode_hint)

        cardName = findViewById(R.id.card_name)
        tilName = findViewById(R.id.til_name)
        etName = findViewById(R.id.et_name)

        btnTabPhone = findViewById(R.id.btn_tab_phone)
        btnTabEmail = findViewById(R.id.btn_tab_email)

        cardPhoneAuth = findViewById(R.id.card_phone_auth)
        tilPhone = findViewById(R.id.til_phone)
        etPhone = findViewById(R.id.et_phone)
        btnSendOtp = findViewById(R.id.btn_send_otp)
        tilOtp = findViewById(R.id.til_otp)
        etOtp = findViewById(R.id.et_otp)
        btnVerify = findViewById(R.id.btn_verify)

        cardEmailAuth = findViewById(R.id.card_email_auth)
        tilEmail = findViewById(R.id.til_email)
        etEmail = findViewById(R.id.et_email)
        tilPassword = findViewById(R.id.til_password)
        etPassword = findViewById(R.id.et_password)
        btnEmailSubmit = findViewById(R.id.btn_email_submit)

        btnGoogleSignIn = findViewById(R.id.btn_google_signin)
        tvStatus = findViewById(R.id.tv_status)
    }

    // ---- Window insets for edge-to-edge ----

    private fun applyInsets() {
        val root = findViewById<View>(R.id.login_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val scroll = view.findViewById<ScrollView>(R.id.login_scroll)
            scroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    // ---- Button wiring ----

    private fun wireButtons() {
        // Account type toggles
        btnTypeNormal.setOnClickListener { accountType = "normal"; refreshToggleStates() }
        btnTypeParent.setOnClickListener { accountType = "parent"; refreshToggleStates() }

        // Mode toggles
        btnModeLogin.setOnClickListener { mode = "login"; refreshToggleStates() }
        btnModeRegister.setOnClickListener { mode = "register"; refreshToggleStates() }

        // Auth Tab toggles
        btnTabPhone.setOnClickListener { authTab = "phone"; refreshToggleStates() }
        btnTabEmail.setOnClickListener { authTab = "email"; refreshToggleStates() }

        // Phone Auth
        btnSendOtp.setOnClickListener { sendCode() }
        btnVerify.setOnClickListener { verifyCode() }
        // Auto-verify when typing 6 digits
        etOtp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (s?.length == 6 && !busy) {
                    verifyCode()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Email Auth
        btnEmailSubmit.setOnClickListener { handleEmailAuth() }

        // Google Sign-In
        btnGoogleSignIn.setOnClickListener { launchGoogleSignIn() }

        // Spring press feedback
        btnTypeNormal.springPress()
        btnTypeParent.springPress()
        btnModeLogin.springPress()
        btnModeRegister.springPress()
        btnTabPhone.springPress()
        btnTabEmail.springPress()
        btnSendOtp.springPress()
        btnVerify.springPress()
        btnEmailSubmit.springPress()
        btnGoogleSignIn.springPress()
    }

    // ---- Toggle visuals ----

    private fun refreshToggleStates() {
        setToggle(btnTypeNormal, accountType == "normal")
        setToggle(btnTypeParent, accountType == "parent")
        setToggle(btnModeLogin, mode == "login")
        setToggle(btnModeRegister, mode == "register")
        setToggle(btnTabPhone, authTab == "phone")
        setToggle(btnTabEmail, authTab == "email")

        // Show name and account type cards only in register mode
        cardName.visibility = if (mode == "register") View.VISIBLE else View.GONE
        cardAccountType.visibility = if (mode == "register") View.VISIBLE else View.GONE

        // Switch visible auth container
        cardPhoneAuth.visibility = if (authTab == "phone") View.VISIBLE else View.GONE
        cardEmailAuth.visibility = if (authTab == "email") View.VISIBLE else View.GONE

        // Update button and hint labels
        btnEmailSubmit.text = if (mode == "register") "Register with Email" else "Sign In with Email"

        labelTypeDesc.text = if (accountType == "parent")
            "Parent / Family account:\nAll safety features + dashboard to monitor linked children for overspeed and emergency alerts."
        else
            "Normal Driver account:\nAccident detection, SOS alerts, emergency contacts, GPS tracking, guardian timer."

        labelModeHint.text = if (mode == "login")
            "Welcome back! Sign in using Phone OTP, Email, or Google."
        else
            "Create your safety account. One phone or email = one account."
    }

    private fun setToggle(btn: MaterialButton, selected: Boolean) {
        if (selected) {
            btn.setBackgroundColor(ContextCompat.getColor(this, R.color.accent))
            btn.setTextColor(ContextCompat.getColor(this, R.color.text_on_accent))
            btn.strokeWidth = 0
        } else {
            btn.setBackgroundColor(Color.TRANSPARENT)
            btn.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            btn.strokeWidth = (1 * resources.displayMetrics.density).toInt()
            btn.strokeColor = ContextCompat.getColorStateList(this, R.color.glass_border)
        }
    }

    // ---- Entrance animation ----

    private fun animateEntrance() {
        val content = findViewById<LinearLayout>(R.id.login_content)
        content.post { content.staggerIn(initialDelayMs = 180L, stepMs = 65L, riseDp = 24f) }
    }

    private fun getNormalizedPhone(): String {
        var value = etPhone.text.toString().replace(Regex("[\\s()-]"), "")
        if (value.startsWith("0")) value = value.substring(1)
        if (!value.startsWith("+")) {
            value = if (value.length == 10) "+91$value" else "+$value"
        }
        return value
    }

    // =========================================================================
    // 1. EMAIL & PASSWORD AUTHENTICATION
    // =========================================================================

    private fun handleEmailAuth() {
        if (busy) return
        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString().trim()

        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            tilEmail.error = "Enter a valid email address"
            return
        }
        tilEmail.error = null

        if (password.length < 6) {
            tilPassword.error = "Password must be at least 6 characters"
            return
        }
        tilPassword.error = null

        val nameVal = etName.text.toString().trim()
        if (mode == "register" && nameVal.isEmpty()) {
            tilName.error = "Enter your full name"
            return
        }
        tilName.error = null

        busy = true
        val isRegister = mode == "register"
        setLoadingState(true, if (isRegister) "Creating your account..." else "Signing in...")

        lifecycleScope.launch {
            try {
                val auth = FirebaseAuth.getInstance()
                if (isRegister) {
                    auth.createUserWithEmailAndPassword(email, password).awaitResult()
                    tvStatus.text = "Account created successfully!"
                    tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.accent))
                    finishProfileWithAuth(name = nameVal, emailAddr = email, phoneNum = "")
                } else {
                    auth.signInWithEmailAndPassword(email, password).awaitResult()
                    tvStatus.text = "Signed in successfully!"
                    tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.accent))
                    finishProfileWithAuth(name = nameVal, emailAddr = email, phoneNum = "")
                }
            } catch (e: Exception) {
                val raw = e.localizedMessage.orEmpty()
                val errorMsg = when {
                    e is FirebaseAuthUserCollisionException ->
                        "This email is already registered. Switch to Sign In mode."
                    e is FirebaseAuthInvalidCredentialsException ->
                        "Invalid email or password. Please verify your credentials."
                    e is FirebaseAuthInvalidUserException ->
                        "No account found with this email. Switch to Register mode."
                    raw.contains("CONFIGURATION_NOT_FOUND", true) ->
                        "Email/Password sign-in is disabled in Firebase Console. Enable this sign-in method to continue."
                    else ->
                        "Authentication error: ${e.localizedMessage}"
                }
                tvStatus.text = errorMsg
                tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.sos))
                setLoadingState(false, errorMsg)

            } finally {
                busy = false
            }
        }
    }

    // =========================================================================
    // 2. GOOGLE SIGN-IN
    // =========================================================================

    private fun launchGoogleSignIn() {
        if (busy) return
        setLoadingState(true, "Launching Google Sign-In...")
        googleSignInClient.signOut().addOnCompleteListener {
            val signInIntent = googleSignInClient.signInIntent
            googleSignInLauncher.launch(signInIntent)
        }
    }

    private fun signInWithGoogleCredential(credential: AuthCredential, googleName: String, googleEmail: String) {
        busy = true
        setLoadingState(true, "Authenticating with Google...")
        lifecycleScope.launch {
            try {
                val result = FirebaseAuth.getInstance().signInWithCredential(credential).awaitResult()
                val user = result.user
                val finalName = etName.text.toString().trim().ifBlank { user?.displayName.orEmpty() }.ifBlank { googleName }.ifBlank { "User" }
                val finalEmail = user?.email.orEmpty().ifBlank { googleEmail }

                tvStatus.text = "Google Sign-In successful!"
                tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.accent))
                finishProfileWithAuth(name = finalName, emailAddr = finalEmail, phoneNum = "")
            } catch (e: Exception) {
                tvStatus.text = "Google Sign-In failed: ${e.localizedMessage}"
                tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.sos))
                setLoadingState(false, "Google Sign-In failed: ${e.localizedMessage}")

            } finally {
                busy = false
            }
        }
    }

    // =========================================================================
    // 3. PHONE & OTP AUTHENTICATION
    // =========================================================================

    private fun sendCode() {
        if (!FamilyRepository.configured || busy) return
        if (otpSendCount >= 2 && android.os.SystemClock.elapsedRealtime() < retryAt) return

        val value = getNormalizedPhone()
        if (!value.matches(Regex("\\+[1-9][0-9]{7,14}"))) {
            tilPhone.error = "Include country code, for example +91 96243 50381"
            return
        }
        tilPhone.error = null

        if (etPhone.text.toString() != value) {
            etPhone.setText(value)
        }

        if (mode == "register" && etName.text.toString().trim().isEmpty()) {
            tilName.error = "Enter your full name"
            return
        }
        tilName.error = null

        if (requestedPhone != value) resendToken = null
        requestedPhone = value
        verificationId = null
        busy = true
        otpSendCount++

        // Cooldown rule:
        // 1st OTP send: Instant resend available (0s delay)
        // 2nd OTP send & beyond: 30s rest timer
        if (otpSendCount >= 2) {
            retryAt = android.os.SystemClock.elapsedRealtime() + 30000L
            startCooldownTimer(30)
        } else {
            retryAt = 0L
            btnSendOtp.isEnabled = true
            btnSendOtp.alpha = 1f
            btnSendOtp.text = "Resend OTP"
        }

        setLoadingState(true, "Requesting SMS verification code...")

        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                busy = false
                tvStatus.text = "Number auto-verified by Android Play Services."
                signInWithPhoneCredential(credential)
            }

            override fun onVerificationFailed(error: FirebaseException) {
                busy = false
                setLoadingState(false, "")
                handleVerificationError(error)
            }

            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                busy = false
                verificationId = id
                resendToken = token
                setLoadingState(false, "Code dispatched to $requestedPhone. Enter the SMS code to continue.")
                if (otpSendCount < 2) {
                    btnSendOtp.isEnabled = true
                    btnSendOtp.alpha = 1f
                    btnSendOtp.text = "Resend OTP"
                }
            }
        }

        val optionsBuilder = PhoneAuthOptions.newBuilder(FirebaseAuth.getInstance())
            .setPhoneNumber(value)
            .setTimeout(60, TimeUnit.SECONDS)
            .setActivity(this)
            .setCallbacks(callbacks)

        resendToken?.let { optionsBuilder.setForceResendingToken(it) }

        PhoneAuthProvider.verifyPhoneNumber(optionsBuilder.build())
    }

    private fun startCooldownTimer(seconds: Int) {
        countDownTimer?.cancel()
        btnSendOtp.isEnabled = false
        btnSendOtp.alpha = 0.6f

        countDownTimer = object : CountDownTimer(seconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val secRemaining = (millisUntilFinished / 1000).toInt() + 1
                btnSendOtp.text = "Resend OTP in ${secRemaining}s"
            }

            override fun onFinish() {
                countDownTimer = null
                btnSendOtp.isEnabled = !busy
                btnSendOtp.alpha = 1f
                btnSendOtp.text = "Resend OTP"
            }
        }.start()
    }

    private fun handleVerificationError(error: FirebaseException) {
        val raw = error.localizedMessage.orEmpty()
        val errorMsg = when {
            raw.contains("CONFIGURATION_NOT_FOUND", true) ->
                "Phone sign-in is not enabled in Firebase Console. Use another sign-in method."
            error is FirebaseTooManyRequestsException || raw.contains("TOO_MANY_REQUESTS", true) ->
                "Daily SMS quota reached (Firebase free tier limit). Try later or use another sign-in method."
            error is FirebaseAuthInvalidCredentialsException ->
                "Invalid mobile number format. Check number and try again."
            raw.contains("app is not authorized", true) || raw.contains("MISSING_ACTIVITY", true) ->
                "Firebase verification error: Add debug SHA-1 to Firebase Console."
            else ->
                "SMS delivery delayed/blocked by carrier: ${error.localizedMessage ?: "Network error"}"
        }
        tvStatus.text = errorMsg
        tvStatus.setTextColor(ContextCompat.getColor(this, R.color.sos))

        // If 1st send, ensure resend button is immediately available
        if (otpSendCount < 2) {
            btnSendOtp.isEnabled = true
            btnSendOtp.alpha = 1f
            btnSendOtp.text = "Resend OTP"
        }
    }

    private fun verifyCode() {
        if (busy) return
        val code = etOtp.text.toString().trim()

        if (!code.matches(Regex("[0-9]{6}"))) {
            tilOtp.error = "Enter a 6-digit OTP code"
            return
        }
        tilOtp.error = null

        val id = verificationId
        if (id != null) {
            // Real SMS or Firebase Console Test number verification
            signInWithPhoneCredential(PhoneAuthProvider.getCredential(id, code))
        } else {
            tilOtp.error = "Request a verification code first."
        }
    }

    private fun signInWithPhoneCredential(credential: PhoneAuthCredential) {
        if (busy) return
        busy = true
        setLoadingState(true, "Verifying code with Firebase...")
        val phoneVal = getNormalizedPhone()
        val nameVal = etName.text.toString().trim()
        lifecycleScope.launch {
            try {
                FirebaseAuth.getInstance().signInWithCredential(credential).awaitResult()
                finishProfileWithAuth(name = nameVal, emailAddr = "", phoneNum = phoneVal)
            } catch (e: Exception) {
                busy = false
                setLoadingState(false, e.localizedMessage ?: "Verification failed. Request a new code.")
            }
        }
    }

    // =========================================================================
    // 4. UNIFIED PROFILE PERSISTENCE & NAVIGATION
    // =========================================================================

    private fun finishProfileWithAuth(name: String, emailAddr: String, phoneNum: String) {
        busy = true
        setLoadingState(true, "Finalizing profile setup...")
        val finalName = name.ifBlank { etName.text.toString().trim() }
            .ifBlank { FirebaseAuth.getInstance().currentUser?.displayName.orEmpty() }
            .ifBlank { "User" }
        val finalPhone = phoneNum.ifBlank { getNormalizedPhone() }
            .ifBlank { FirebaseAuth.getInstance().currentUser?.phoneNumber.orEmpty() }
        val finalEmail = emailAddr.ifBlank { etEmail.text.toString().trim() }
            .ifBlank { FirebaseAuth.getInstance().currentUser?.email.orEmpty() }

        lifecycleScope.launch {
            try {
                FamilyRepository.finishAccountDirect(
                    mode = mode,
                    displayName = finalName,
                    phoneNum = finalPhone,
                    accountRole = accountType,
                    emailAddr = finalEmail
                )
                tvStatus.text = "Setup completed successfully!"
                tvStatus.setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.accent))
                enter()
            } catch (e: Exception) {
                setLoadingState(false, e.localizedMessage ?: "Failed to finalize account")
            } finally {
                busy = false
            }
        }
    }

    // ---- UI helpers ----

    private fun setLoadingState(loading: Boolean, message: String) {
        if (message.isNotBlank()) tvStatus.text = message
        tvStatus.setTextColor(ContextCompat.getColor(this, if (loading) R.color.text_secondary else R.color.accent))
        etPhone.isEnabled = !loading
        etEmail.isEnabled = !loading
        etPassword.isEnabled = !loading
        btnModeLogin.isEnabled = !loading
        btnModeRegister.isEnabled = !loading
        btnTypeNormal.isEnabled = !loading
        btnTypeParent.isEnabled = !loading
        btnTabPhone.isEnabled = !loading
        btnTabEmail.isEnabled = !loading
        btnSendOtp.isEnabled = !loading && (otpSendCount < 2 || android.os.SystemClock.elapsedRealtime() >= retryAt)
        btnVerify.isEnabled = !loading
        btnVerify.alpha = if (loading) 0.5f else 1f
        btnEmailSubmit.isEnabled = !loading
        btnEmailSubmit.alpha = if (loading) 0.5f else 1f
        btnGoogleSignIn.isEnabled = !loading
        btnGoogleSignIn.alpha = if (loading) 0.5f else 1f
    }

    private fun enter() {
        countDownTimer?.cancel()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // ---- Lifecycle & State saving ----

    override fun onDestroy() {
        countDownTimer?.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("verificationId", verificationId)
        outState.putString("requestedPhone", requestedPhone)
        outState.putInt("otpSendCount", otpSendCount)
        outState.putLong("retryAt", retryAt)
        outState.putString("accountType", accountType)
        outState.putString("mode", mode)
        outState.putString("authTab", authTab)
        super.onSaveInstanceState(outState)
    }
}
