package com.example.obstacles

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlin.math.min

class MainActivity : ComponentActivity() {

    private lateinit var gameArea: FrameLayout
    private lateinit var car: ImageView
    private lateinit var btnLeft: ImageButton
    private lateinit var btnRight: ImageButton
    private lateinit var heart1: ImageView
    private lateinit var heart2: ImageView
    private lateinit var heart3: ImageView

    private lateinit var lanesContainer: LinearLayout
    private lateinit var laneViews: Array<FrameLayout>
    private lateinit var carOverlay: FrameLayout

    private var lives = 3
    private var carLane = 1

    private var isReady = false
    private var isRunning = false
    private var lastFrameNanos = 0L
    private val choreographer: Choreographer = Choreographer.getInstance()

    private var carAnimator: ValueAnimator? = null
    private var carSizePx = 0

    private val baseObstacleSpeed by lazy {
        520f * resources.displayMetrics.density
    }

    private val obstacles = mutableListOf<Obstacle>()
    private val obstacleTypes = listOf(
        ObstacleType(R.drawable.ic_obstacle_cone, 96, 1.05f),
        ObstacleType(R.drawable.ic_obstacle_barrier, 118, 1.2f),
        ObstacleType(R.drawable.ic_obstacle_tire, 92, 0.9f)
    )

    private val random = java.util.Random()
    private var spawnTimer = 0f
    private var nextSpawnIn = randomSpawnInterval()

    private val tmpRectA = Rect()
    private val tmpRectB = Rect()
    private val tmpLocA = IntArray(2)
    private val tmpLocB = IntArray(2)

    private data class Obstacle(
        val view: ImageView,
        var lane: Int = 0,
        var y: Float = 0f,
        var active: Boolean = false,
        var speed: Float = 0f
    )

    private data class ObstacleType(
        val drawableRes: Int,
        val sizeDp: Int,
        val speedMultiplier: Float
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        carLane = 1

        gameArea = findViewById(R.id.gameArea)
        car = findViewById(R.id.car)
        btnLeft = findViewById(R.id.btnLeft)
        btnRight = findViewById(R.id.btnRight)
        heart1 = findViewById(R.id.heart1)
        heart2 = findViewById(R.id.heart2)
        heart3 = findViewById(R.id.heart3)

        btnLeft.setOnTouchListener { view, event -> handleMoveTouch(event, -1, view) }
        btnRight.setOnTouchListener { view, event -> handleMoveTouch(event, 1, view) }

        gameArea.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    gameArea.viewTreeObserver.removeOnGlobalLayoutListener(this)

                    setupLanes()
                    setupCarOverlay()
                    setupObstaclesPool()

                    lanesContainer.viewTreeObserver.addOnGlobalLayoutListener(
                        object : ViewTreeObserver.OnGlobalLayoutListener {
                            override fun onGlobalLayout() {
                                lanesContainer.viewTreeObserver.removeOnGlobalLayoutListener(this)
                                carLane = 1
                                placeCarInitial()
                                isReady = true
                                startGameLoop()
                            }
                        }
                    )
                }
            }
        )
    }

    private fun setupLanes() {
        lanesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        laneViews = Array(3) {
            FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
            }
        }

        laneViews.forEach { lanesContainer.addView(it) }
        gameArea.addView(lanesContainer)
    }

    private fun setupCarOverlay() {
        carOverlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        gameArea.addView(carOverlay)

        btnLeft.bringToFront()
        btnRight.bringToFront()
        heart1.bringToFront()
        heart2.bringToFront()
        heart3.bringToFront()
    }

    private fun placeCarInitial() {
        (car.parent as? ViewGroup)?.removeView(car)

        carSizePx = dpToPx(60)
        val bottomMargin = computeCarBottomMargin()
        val left = laneCenterX(carLane) - carSizePx / 2

        val lp = FrameLayout.LayoutParams(carSizePx, carSizePx).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = left
            this.bottomMargin = bottomMargin
        }

        carOverlay.addView(car, lp)
    }

    private fun computeCarBottomMargin(): Int {
        val topBtn = min(btnLeft.top, btnRight.top)
        val marginFromBottom = (gameArea.height - topBtn) + dpToPx(10)
        return marginFromBottom.coerceAtLeast(dpToPx(16))
    }

    private fun laneCenterX(lane: Int): Int {
        val l = lane.coerceIn(0, 2)
        val left = laneViews[l].left
        val w = laneViews[l].width
        return left + w / 2
    }

    private fun moveCar(direction: Int) {
        if (!isReady) return

        val wrapLeft = (carLane == 0 && direction < 0)
        val wrapRight = (carLane == 2 && direction > 0)

        if (wrapLeft) {
            carLane = 2
            animateCarWrap(exitToLeft = true, targetLane = 2)
            return
        }

        if (wrapRight) {
            carLane = 0
            animateCarWrap(exitToLeft = false, targetLane = 0)
            return
        }

        val target = (carLane + direction).coerceIn(0, 2)
        carLane = target
        animateCarToLane(target)
    }

    private fun animateCarToLane(targetLane: Int) {
        val lp = car.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetLeft = laneCenterX(targetLane) - carSizePx / 2

        if (lp.leftMargin == targetLeft) return

        carAnimator?.cancel()
        carAnimator = ValueAnimator.ofInt(lp.leftMargin, targetLeft).apply {
            duration = 140L
            addUpdateListener { anim ->
                val v = anim.animatedValue as Int
                setCarLeftMargin(v)
            }
            start()
        }
    }

    private fun animateCarWrap(exitToLeft: Boolean, targetLane: Int) {
        val lp = car.layoutParams as? FrameLayout.LayoutParams ?: return
        val overlayW = carOverlay.width
        if (overlayW <= 0) {
            animateCarToLane(targetLane)
            return
        }

        val exitLeft = -carSizePx - dpToPx(12)
        val exitRight = overlayW + dpToPx(12)
        val entryLeft = exitLeft
        val entryRight = exitRight

        val exitTarget = if (exitToLeft) exitLeft else exitRight
        val entryStart = if (exitToLeft) entryRight else entryLeft
        val finalLeft = laneCenterX(targetLane) - carSizePx / 2

        carAnimator?.cancel()

        val first = ValueAnimator.ofInt(lp.leftMargin, exitTarget).apply {
            duration = 140L
            addUpdateListener { anim ->
                val v = anim.animatedValue as Int
                setCarLeftMargin(v)
            }
        }

        first.addListener(object : android.animation.Animator.AnimatorListener {
            override fun onAnimationStart(animation: android.animation.Animator) {}
            override fun onAnimationEnd(animation: android.animation.Animator) {
                setCarLeftMargin(entryStart)
                carAnimator = ValueAnimator.ofInt(entryStart, finalLeft).apply {
                    duration = 160L
                    addUpdateListener { anim ->
                        val v = anim.animatedValue as Int
                        setCarLeftMargin(v)
                    }
                    start()
                }
            }

            override fun onAnimationCancel(animation: android.animation.Animator) {}
            override fun onAnimationRepeat(animation: android.animation.Animator) {}
        })

        carAnimator = first
        first.start()
    }

    private fun setCarLeftMargin(left: Int) {
        val lp = car.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.leftMargin == left) return
        lp.leftMargin = left
        car.layoutParams = lp
    }

    private fun handleMoveTouch(event: MotionEvent, direction: Int, view: View): Boolean {
        return when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                moveCar(direction)
                true
            }

            MotionEvent.ACTION_UP -> {
                view.performClick()
                true
            }

            MotionEvent.ACTION_CANCEL -> true
            else -> false
        }
    }

    private fun setupObstaclesPool() {
        repeat(6) {
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                visibility = View.INVISIBLE
            }
            obstacles += Obstacle(view = iv, y = 0f, active = false, speed = 0f)
        }
    }

    private fun startGameLoop() {
        if (!isReady) return
        if (isRunning) return
        isRunning = true
        lastFrameNanos = 0L
        choreographer.postFrameCallback(frameCallback)
    }

    private fun stopGameLoop() {
        isRunning = false
        choreographer.removeFrameCallback(frameCallback)
    }

    private val frameCallback: Choreographer.FrameCallback =
        Choreographer.FrameCallback { frameTimeNanos ->
            if (!isRunning || !isReady) return@FrameCallback

            if (lastFrameNanos == 0L) lastFrameNanos = frameTimeNanos
            val dt = (frameTimeNanos - lastFrameNanos) / 1_000_000_000f
            lastFrameNanos = frameTimeNanos

            updateObstacles(dt)
            maybeSpawnObstacle(dt)

            choreographer.postFrameCallback(frameCallback)
        }

    private fun updateObstacles(dt: Float) {
        val laneHeight = laneViews[0].height
        if (laneHeight <= 0) return

        rectOnScreen(car, tmpRectA, 0.18f, tmpLocA)

        for (o in obstacles) {
            if (!o.active) continue

            o.y += o.speed * dt

            if (o.y > laneHeight + o.view.height) {
                deactivateObstacle(o)
                continue
            }

            updateTopMargin(o.view, o.y.toInt())

            rectOnScreen(o.view, tmpRectB, 0.14f, tmpLocB)
            if (Rect.intersects(tmpRectA, tmpRectB)) {
                onCrash(o)
                break
            }
        }
    }

    private fun rectOnScreen(view: View, out: Rect, insetFraction: Float, loc: IntArray) {
        view.getLocationOnScreen(loc)
        val left = loc[0]
        val top = loc[1]
        out.set(left, top, left + view.width, top + view.height)

        val insetX = (out.width() * insetFraction).toInt()
        val insetY = (out.height() * insetFraction).toInt()
        out.inset(insetX, insetY)
    }

    private fun maybeSpawnObstacle(dt: Float) {
        spawnTimer += dt
        if (spawnTimer < nextSpawnIn) return

        val free = obstacles.firstOrNull { !it.active } ?: return
        val type = obstacleTypes[random.nextInt(obstacleTypes.size)]
        val sizePx = dpToPx(type.sizeDp)

        free.lane = random.nextInt(3)
        free.y = -sizePx.toFloat()
        free.speed = baseObstacleSpeed * type.speedMultiplier
        free.active = true

        free.view.setImageResource(type.drawableRes)
        free.view.visibility = View.VISIBLE

        attachToLane(free.view, free.lane, sizePx)
        updateTopMargin(free.view, free.y.toInt())

        spawnTimer = 0f
        nextSpawnIn = randomSpawnInterval()
    }

    private fun attachToLane(view: ImageView, lane: Int, sizePx: Int) {
        val target = laneViews[lane]

        if (view.parent !== target) {
            (view.parent as? ViewGroup)?.removeView(view)

            val lp = FrameLayout.LayoutParams(sizePx, sizePx).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = 0
            }
            target.addView(view, lp)
        } else {
            val lp = view.layoutParams as FrameLayout.LayoutParams
            lp.width = sizePx
            lp.height = sizePx
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            view.requestLayout()
        }
    }

    private fun updateTopMargin(view: View, top: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.topMargin == top) return
        lp.topMargin = top
        view.requestLayout()
    }

    private fun deactivateObstacle(o: Obstacle) {
        o.active = false
        o.view.visibility = View.INVISIBLE
        (o.view.parent as? ViewGroup)?.removeView(o.view)
    }

    private fun onCrash(o: Obstacle) {
        deactivateObstacle(o)

        lives--
        updateHearts()

        vibrate()
        Toast.makeText(this, getString(R.string.toast_crash), Toast.LENGTH_SHORT).show()

        if (lives <= 0) {
            Toast.makeText(this, getString(R.string.toast_restart), Toast.LENGTH_SHORT).show()
            resetGame()
        }
    }

    private fun updateHearts() {
        heart1.visibility = if (lives >= 1) View.VISIBLE else View.INVISIBLE
        heart2.visibility = if (lives >= 2) View.VISIBLE else View.INVISIBLE
        heart3.visibility = if (lives >= 3) View.VISIBLE else View.INVISIBLE
    }

    private fun resetGame() {
        lives = 3
        updateHearts()

        obstacles.forEach { deactivateObstacle(it) }

        carLane = 1
        placeCarInitial()

        spawnTimer = 0f
        nextSpawnIn = randomSpawnInterval()
    }

    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }

        val ok = vibrator?.let {
            if (!it.hasVibrator()) return@let false
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    it.vibrate(
                        android.os.VibrationEffect.createOneShot(
                            200,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    it.vibrate(200)
                }
                true
            } catch (_: Exception) {
                false
            }
        } ?: false

        if (!ok) {
            val target = if (::gameArea.isInitialized) gameArea else window?.decorView
            target?.performHapticFeedback(
                HapticFeedbackConstants.LONG_PRESS,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING or
                        HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
            )
        }
    }

    private fun dpToPx(dp: Int): Int {
        val density = resources.displayMetrics.density
        return (dp * density + 0.5f).toInt()
    }

    private fun randomSpawnInterval(): Float {
        return 0.7f + random.nextFloat() * 0.5f
    }

    override fun onPause() {
        super.onPause()
        stopGameLoop()
        carAnimator?.cancel()
        carAnimator = null
    }

    override fun onResume() {
        super.onResume()
        if (isReady) {
            val lp = car.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.bottomMargin = computeCarBottomMargin()
                car.layoutParams = lp
                animateCarToLane(carLane)
            }
            startGameLoop()
        }
    }
}
