package wtf.mazy.peel.activities

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import wtf.mazy.peel.databinding.ActivityToolbarBaseBinding
import wtf.mazy.peel.model.DataLoad
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.ui.ProtectionGate
import wtf.mazy.peel.ui.common.PeelActivity
import wtf.mazy.peel.util.applyBottomScreenInsets
import wtf.mazy.peel.util.applyToolbarScreenInsets
import wtf.mazy.peel.util.disableSystemBarContrastEnforcement

abstract class ToolbarBaseActivity<VB : ViewBinding> : PeelActivity() {

    private lateinit var _binding: VB
    protected val binding
        get() = _binding

    private lateinit var baseBinding: ActivityToolbarBaseBinding

    abstract fun inflateBinding(layoutInflater: LayoutInflater): VB

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        disableSystemBarContrastEnforcement()
        super.onCreate(savedInstanceState)

        baseBinding = ActivityToolbarBaseBinding.inflate(layoutInflater)
        setContentView(baseBinding.root)
        applyToolbarScreenInsets()

        _binding = inflateBinding(layoutInflater)
        baseBinding.activityContent.addView(_binding.root)

        val toolbar = baseBinding.toolbar.topAppBar
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        toolbar.setNavigationOnClickListener { finish() }
    }

    // A screen restored after the process was stopped comes up before the data is open, and
    // would otherwise show and save the defaults over the stored settings.
    protected fun whenDataReady(build: () -> Unit) {
        if (DataManager.load.value == DataLoad.Ready) {
            build()
            return
        }
        baseBinding.root.visibility = View.INVISIBLE
        lifecycleScope.launch {
            DataManager.load.first { it == DataLoad.Ready }
            baseBinding.root.visibility = View.VISIBLE
            build()
        }
    }

    private var unlockNeeded: (() -> Boolean)? = null
    private var unlockedAlready = false
    private var asking = false
    private var pickerOpen = false

    // The screen stops while its own picker (an icon, a certificate) is up; that is not leaving
    // it, so the unlock holds.
    protected fun pickerOpening() {
        pickerOpen = true
    }

    // Like a protected web app's lock, the pass ends when the screen is left, which turning the
    // screen off also does. [needed] is asked again on return: the lock can be switched on here.
    protected fun requireUnlock(needed: () -> Boolean, unlocked: Boolean = false) {
        unlockNeeded = needed
        unlockedAlready = unlocked
        if (needed()) hideFromRecents()
        askIfLocked()
    }

    private fun askIfLocked() {
        val needed = unlockNeeded ?: return
        val gate: UnlockPass by viewModels()
        if (gate.passed || asking) return
        baseBinding.root.visibility = View.INVISIBLE
        // The prompt never answers when asked for out of sight; coming back asks.
        if (supportFragmentManager.isStateSaved) return
        asking = true
        val deny = {
            asking = false
            finish()
        }
        val isProtected = needed()
        ProtectionGate.require(this, isProtected, unlockedAlready, onDenied = deny) {
            asking = false
            gate.passed = true
            gate.proven = isProtected && !unlockedAlready
            baseBinding.root.visibility = View.VISIBLE
            onUnlocked()
        }
    }

    protected val isUnlocked: Boolean
        get() {
            val gate: UnlockPass by viewModels()
            return gate.passed
        }

    /**
     * For a lock that was switched on elsewhere after this screen was shown: true when the user has
     * unlocked it, otherwise the screen asks again and [onUnlocked] follows.
     */
    protected fun confirmStillUnlocked(): Boolean {
        if (unlockNeeded?.invoke() != true) return true
        val gate: UnlockPass by viewModels()
        if (gate.passed && (gate.proven || unlockedAlready)) return true
        // Out of sight no prompt can show; coming back asks.
        if (asking || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        gate.passed = false
        askIfLocked()
        return gate.passed
    }

    protected open fun onUnlocked() = Unit

    // Recents' own switch only exists from 13; the secure flag also keeps screenshots out.
    private fun hideFromRecents() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onResume() {
        super.onResume()
        pickerOpen = false
    }

    override fun onPause() {
        super.onPause()
        if (unlockNeeded?.invoke() == true) hideFromRecents()
    }

    override fun onStart() {
        super.onStart()
        if (!isChangingConfigurations && !pickerOpen) askIfLocked()
    }

    override fun onStop() {
        super.onStop()
        val needed = unlockNeeded ?: return
        if (isChangingConfigurations || asking || pickerOpen) return
        val gate: UnlockPass by viewModels()
        gate.passed = false
        unlockedAlready = false
        if (needed()) baseBinding.root.visibility = View.INVISIBLE
    }

    class UnlockPass : ViewModel() {
        var passed = false
        var proven = false
    }

    fun setToolbarTitle(title: String) {
        supportActionBar?.title = title
    }

    // The container pads itself past the navigation bar and keyboard; this only keeps the focused
    // field in view when the keyboard rises.
    protected fun setupScrollInsets(scrollContainer: ViewGroup) {
        scrollContainer.applyBottomScreenInsets()
        var keyboardHeight = 0

        ViewCompat.setOnApplyWindowInsetsListener(baseBinding.activityContent) { view, insets ->
            keyboardHeight = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (keyboardHeight > 0) {
                scrollContainer.post { scrollToFocused(scrollContainer, keyboardHeight) }
            }
            ViewCompat.onApplyWindowInsets(view, insets)
        }

        scrollContainer.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            if (keyboardHeight > 0 && newFocus != null && newFocus.isDescendantOf(scrollContainer)) {
                scrollContainer.post { scrollToFocused(scrollContainer, keyboardHeight) }
            }
        }
    }

    private fun scrollToFocused(scrollContainer: ViewGroup, keyboardHeight: Int) {
        val focused = currentFocus ?: return
        if (!focused.isDescendantOf(scrollContainer)) return

        val focusedBottom = focused.screenY() + focused.height
        val visibleBottom = scrollContainer.screenY() + scrollContainer.height - keyboardHeight
        val overflow = focusedBottom - visibleBottom

        if (overflow > 0) {
            val dy = overflow + (16 * resources.displayMetrics.density).toInt()
            when (scrollContainer) {
                is NestedScrollView -> scrollContainer.smoothScrollBy(0, dy)
                is RecyclerView -> scrollContainer.smoothScrollBy(0, dy)
            }
        }
    }

    private fun View.screenY(): Int {
        val location = IntArray(2)
        getLocationOnScreen(location)
        return location[1]
    }

    private fun View.isDescendantOf(ancestor: View): Boolean {
        var current: View? = this
        while (current != null) {
            if (current == ancestor) return true
            current = current.parent as? View
        }
        return false
    }
}
