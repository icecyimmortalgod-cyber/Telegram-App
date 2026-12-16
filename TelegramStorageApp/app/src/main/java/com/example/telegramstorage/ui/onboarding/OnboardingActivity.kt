package com.example.telegramstorage.ui.onboarding

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.telegramstorage.R
import com.example.telegramstorage.databinding.ActivityOnboardingBinding
import com.example.telegramstorage.ui.auth.LoginActivity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Three swipeable intro pages, shown once on a new install before sign-in. */
class OnboardingActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var binding: ActivityOnboardingBinding
    private val sound = OnboardingSound()
    private var muted = false
    private var shownPage = -1
    private var sensors: SensorManager? = null
    private var lastRoll = Float.NaN
    private var lastPitch = Float.NaN
    private val rotation = FloatArray(9)
    private val orientation = FloatArray(3)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyInsets()

        muted = savedInstanceState?.getBoolean(STATE_MUTED) ?: false
        showMuteState()
        binding.muteButton.setOnClickListener {
            muted = !muted
            showMuteState()
        }
        binding.nextButton.setOnClickListener {
            val t = binding.stage.position
            if (t >= LAST - 0.01f) finishOnboarding() else binding.stage.goTo((t + 0.01f).toInt() + 1)
        }
        dots().forEachIndexed { page, dot -> dot.setOnClickListener { binding.stage.goTo(page) } }

        binding.stage.onPosition = ::showPosition
        binding.stage.onLock = {
            binding.stage.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (!muted) sound.lockClick()
        }
        val page = savedInstanceState?.getInt(STATE_PAGE) ?: 0
        binding.stage.jumpTo(page)
        showPosition(page.toFloat())
    }

    override fun onResume() {
        super.onResume()
        lastRoll = Float.NaN
        sensors = (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.also { manager ->
            manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let {
                manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    override fun onPause() {
        sensors?.unregisterListener(this)
        sensors = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, binding.stage.position.roundToInt())
        outState.putBoolean(STATE_MUTED, muted)
    }

    override fun onDestroy() {
        sound.release()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotation, event.values)
        SensorManager.getOrientation(rotation, orientation)
        val pitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
        val roll = Math.toDegrees(orientation[2].toDouble()).toFloat()
        if (!lastRoll.isNaN()) {
            val dRoll = roll - lastRoll
            val dPitch = lastPitch - pitch // Android's pitch sign is the reverse of the design's beta.
            // Ignore the jump when an angle wraps around.
            if (abs(dRoll) < 45f && abs(dPitch) < 45f) binding.stage.tilt(dRoll, dPitch)
        }
        lastRoll = roll
        lastPitch = pitch
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun finishOnboarding() {
        markSeen(this)
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // The design is a phone column at most 430dp wide, centred on larger screens.
        val maxWidth = (430 * resources.displayMetrics.density).roundToInt()
        binding.root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val available = view.width - view.paddingLeft - view.paddingRight
            val wanted = if (available > maxWidth) maxWidth else ViewGroup.LayoutParams.MATCH_PARENT
            val params = binding.column.layoutParams as FrameLayout.LayoutParams
            if (params.width != wanted) {
                params.width = wanted
                binding.column.post { binding.column.layoutParams = params }
            }
        }
    }

    private fun texts() = listOf(binding.pageOne, binding.pageTwo, binding.pageThree)

    private fun dots() = listOf(binding.dotOne, binding.dotTwo, binding.dotThree)

    private fun showPosition(t: Float) {
        texts().forEachIndexed { i, text ->
            val visibility = max(0f, 1 - abs(t - i) * 2)
            if (text.alpha != visibility) {
                text.alpha = visibility
                blur(text, (1 - visibility) * 8)
            }
        }
        val page = t.roundToInt()
        if (page != shownPage) showPage(page)
    }

    private fun blur(view: View, radiusDp: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val radius = radiusDp * resources.displayMetrics.density
        view.setRenderEffect(
            if (radius < 0.5f) null else RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL),
        )
    }

    private fun showPage(page: Int) {
        val first = shownPage == -1
        shownPage = page
        val last = page == LAST
        texts().forEachIndexed { i, text ->
            text.importantForAccessibility =
                if (i == page) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        dots().forEachIndexed { i, dot -> dot.setOn(i == page, animate = !first) }
        binding.stage.contentDescription = getString(
            when (page) {
                0 -> R.string.onboarding_art_one
                1 -> R.string.onboarding_art_two
                else -> R.string.onboarding_art_three
            },
        )
        showFooter(last, animate = !first)
    }

    private fun showFooter(last: Boolean, animate: Boolean) {
        val density = resources.displayMetrics.density
        val button = binding.nextButton
        binding.dots.visibility = if (last) View.GONE else View.VISIBLE
        button.layoutParams = button.layoutParams.apply {
            width = if (last) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            height = ((if (last) 56 else 52) * density).roundToInt()
        }
        button.textSize = if (last) 17f else 16f
        button.typeface = ResourcesCompat.getFont(this, R.font.onboarding_inter_bold)
        button.text = getString(if (last) R.string.onboarding_get_started else R.string.onboarding_arrow)
        button.contentDescription = getString(if (last) R.string.onboarding_get_started_label else R.string.onboarding_next)
        button.animate().cancel()
        button.alpha = 1f
        button.scaleX = 1f
        button.scaleY = 1f
        if (last && animate) {
            button.alpha = 0.4f
            button.scaleX = 0.92f
            button.scaleY = 0.92f
            button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(450)
                .setInterpolator(PathInterpolator(0.2f, 0.8f, 0.2f, 1f)).start()
        }
    }

    private fun showMuteState() {
        binding.muteButton.setImageResource(if (muted) R.drawable.ic_onboarding_muted else R.drawable.ic_onboarding_sound)
        binding.muteButton.contentDescription =
            getString(if (muted) R.string.onboarding_unmute else R.string.onboarding_mute)
    }

    companion object {
        private const val PREFS = "onboarding"
        private const val KEY_SEEN = "seen"
        private const val STATE_PAGE = "page"
        private const val STATE_MUTED = "muted"
        private const val LAST = OnboardingMotion.PAGES - 1

        fun wasSeen(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SEEN, false)

        fun markSeen(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SEEN, true).apply()
        }
    }
}
