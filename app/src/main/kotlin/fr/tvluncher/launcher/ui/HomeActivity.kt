package fr.tvluncher.launcher.ui

import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import fr.tvluncher.launcher.HomeButtonService
import fr.tvluncher.launcher.R
import fr.tvluncher.launcher.data.AppInfo
import fr.tvluncher.launcher.data.AppRepository
import fr.tvluncher.launcher.data.Artworks
import fr.tvluncher.launcher.data.DisplayedArtwork
import fr.tvluncher.launcher.data.DockSeeder
import fr.tvluncher.launcher.data.ImageSource
import fr.tvluncher.launcher.data.Season
import fr.tvluncher.launcher.data.Prefs
import fr.tvluncher.launcher.data.Wallpapers
import fr.tvluncher.launcher.databinding.ActivityHomeBinding
import fr.tvluncher.launcher.databinding.ViewQuickPillBinding
import fr.tvluncher.launcher.fire.FireSound
import fr.tvluncher.launcher.util.CrashGuard
import fr.tvluncher.launcher.util.Accent
import fr.tvluncher.launcher.util.Launch
import fr.tvluncher.launcher.util.Volume
import fr.tvluncher.launcher.update.UpdatePrompt
import fr.tvluncher.launcher.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The home screen: a painting (or a wallpaper), the clock, a quick panel and one
 * row of favourites in a glass dock.
 *
 * Deliberately a single activity with no fragments and no nested scrolling. Every
 * d-pad press has to resolve into one focus change and one scroll, and the fewer
 * view layers there are between the remote and the tile, the less there is to drop
 * a frame over.
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding
    private lateinit var prefs: Prefs
    private lateinit var repository: AppRepository
    private lateinit var adapter: AppTileAdapter
    private var statusPill: StatusPill? = null
    private lateinit var volume: Volume

    /** Key of the image on screen, so a refresh never re-decodes the same file. */
    private var shownArtworkId: String? = null
    private var wallpaperJob: Job? = null

    /** "Show only the artwork": everything but the painting and its label is hidden. */
    private var uiHidden = false

    /** Cached so the tile menu can act on positions without re-reading prefs. */
    private var favouriteApps: List<AppInfo> = emptyList()

    private lateinit var gridAdapter: AppTileAdapter
    /** Everything installed that is not on the dock and not hidden. */
    private var gridApps: List<AppInfo> = emptyList()

    /** True while the grid has slid up over the picture. */
    private var gridMode = false
    /** Grid translationY while it rests under the dock, peeking. Known after layout. */
    private var gridRestY = 0f
    /** Dock tile to return to when leaving the grid. */
    private var lastDockPosition = 0

    /** Id of the dock app being moved with left/right, or null. */
    private var movingId: String? = null

    private val fireSound = FireSound()

    /** Tint of the glass surfaces, taken from the background; null until known. */
    private var accent: Int? = null
    private var accentAnimator: android.animation.ValueAnimator? = null

    /** The quick panel shows its controls only while focus is inside it. */
    private var panelExpanded = false

    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleHide = Runnable {
        // Not while a dialog, the grid or a move is in progress.
        if (hasWindowFocus() && !gridMode && movingId == null && !uiHidden) setUiHidden(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs.get(this)
        repository = AppRepository.get(this)

        // A launcher is what the user stares at; letting the panel dim mid-browse
        // is a worse experience than the negligible power it saves.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setUpRow()
        setUpGrid()
        setUpPill()
        setUpButtons()
        setUpQuickPanel()
        observe()

        // Back on the home screen means "already home": swallowing it stops the
        // system from finishing the activity and leaving a black screen behind.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (uiHidden) {
                    setUiHidden(false)
                    return
                }
                if (gridMode) {
                    exitGrid()
                    return
                }
                binding.favouritesRow.scrollToPosition(0)
                focusFirstTile()
            }
        })

        lifecycleScope.launch {
            // Survived long enough to be considered a good build.
            delay(HEALTHY_AFTER_MS)
            CrashGuard.markHealthy(this@HomeActivity)
        }
    }

    private fun setUpRow() {
        adapter = AppTileAdapter(
            layoutRes = R.layout.item_app_tile,
            scope = lifecycleScope,
            animations = { prefs.animationsEnabled },
            showLabels = { prefs.showLabels },
            labelOnFocus = { false },
            onClick = { app -> Launch.app(this, app) },
            onLongClick = { app -> showTileMenu(app) },
        )

        val row = binding.favouritesRow
        row.layoutManager = CenteringLayoutManager(this)
        row.setHasFixedSize(true)
        // The row holds a handful of tiles; keeping them all alive removes the
        // rebind (and the icon lookup) from every single d-pad press.
        row.setItemViewCacheSize(12)
        // Nothing on this row is inserted or removed while it is on screen, and a
        // change animation would only fight the focus animation for frames.
        row.itemAnimator = null
        row.adapter = adapter
    }

    /**
     * The tvOS layout: the dock is the top row, every other app sits in a grid
     * below it with its first row peeking. Down from the dock slides the whole
     * screen up; up from the grid's first row slides it back.
     *
     * The grid is laid out at the top of the screen and placed with translationY
     * alone, so the slide never triggers a layout pass. Because focus search
     * ignores translation, crossing between dock and grid is handled explicitly
     * in [dispatchKeyEvent], and whichever side is off screen has its focus
     * blocked so the d-pad can never land on something invisible.
     */
    private fun setUpGrid() {
        gridAdapter = AppTileAdapter(
            layoutRes = R.layout.item_home_grid,
            scope = lifecycleScope,
            animations = { prefs.animationsEnabled },
            showLabels = { prefs.showLabels },
            labelOnFocus = { true },
            onClick = { app -> Launch.app(this, app) },
            onLongClick = { app -> showGridMenu(app) },
        )
        val grid = binding.homeGrid
        grid.layoutManager = GridLayoutManager(this, GRID_COLUMNS).apply {
            // The title spans the row; apps take one cell each.
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (position == 0) GRID_COLUMNS else 1
            }
        }
        grid.setHasFixedSize(true)
        grid.itemAnimator = null
        grid.setItemViewCacheSize(GRID_COLUMNS * 2)
        // Positions inside the grid adapter stay 0-based (bindingAdapterPosition);
        // only absolute lookups on the RecyclerView add GRID_HEADER.
        grid.adapter = ConcatAdapter(GridHeaderAdapter(), gridAdapter)

        binding.root.doOnLayout { root ->
            val top = resources.getDimensionPixelSize(R.dimen.home_grid_top)
            val peek = resources.getDimensionPixelSize(R.dimen.home_grid_peek)
            grid.layoutParams = grid.layoutParams.apply { height = root.height - top }
            gridRestY = (root.height - peek).toFloat()
            setGridMode(gridMode, animate = false)
        }
    }

    private fun setGridMode(on: Boolean, animate: Boolean = prefs.animationsEnabled) {
        gridMode = on
        binding.homeGrid.descendantFocusability =
            if (on) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val shelfFocus = if (on) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        binding.favouritesRow.descendantFocusability = shelfFocus
        binding.quickPanel.descendantFocusability = shelfFocus

        val top = resources.getDimensionPixelSize(R.dimen.home_grid_top).toFloat()
        val shelfY = if (on) -(gridRestY - top) else 0f
        listOf(binding.clockBlock, binding.quickPanel, binding.artCredit, binding.rowContainer)
            .forEach { slide(it, shelfY, animate) }
        slide(binding.homeGrid, if (on) top else gridRestY, animate)

        val dim = if (on) GRID_DIM else baseDim()
        binding.dimLayer.animate().cancel()
        if (animate) {
            binding.dimLayer.animate().alpha(dim).setDuration(SLIDE_MS).start()
        } else {
            binding.dimLayer.alpha = dim
        }
    }

    private fun slide(view: View, y: Float, animate: Boolean) {
        view.animate().cancel()
        if (animate) {
            view.animate().translationY(y).setDuration(SLIDE_MS)
                .setInterpolator(SLIDE_INTERPOLATOR).start()
        } else {
            view.translationY = y
        }
    }

    private fun enterGrid(from: View) {
        if (gridApps.isEmpty()) return
        lastDockPosition = binding.favouritesRow.findContainingViewHolder(from)
            ?.bindingAdapterPosition?.takeIf { it != RecyclerView.NO_POSITION } ?: 0

        // Land in the column under the tile we came from, like tvOS.
        val fromX = IntArray(2).also { from.getLocationOnScreen(it) }[0] + from.width / 2
        val gridX = IntArray(2).also { binding.homeGrid.getLocationOnScreen(it) }[0]
        val cell = (binding.homeGrid.width / GRID_COLUMNS).coerceAtLeast(1)
        val column = ((fromX - gridX) / cell).coerceIn(0, GRID_COLUMNS - 1)
        val target = column.coerceAtMost(gridApps.lastIndex)

        setGridMode(true)
        binding.homeGrid.scrollToPosition(0)
        binding.homeGrid.post {
            binding.homeGrid.findViewHolderForAdapterPosition(target + GRID_HEADER)?.itemView?.requestFocus()
        }
    }

    private fun exitGrid() {
        setGridMode(false)
        binding.homeGrid.scrollToPosition(0)
        binding.favouritesRow.post {
            val holder = binding.favouritesRow.findViewHolderForAdapterPosition(lastDockPosition)
            if (holder != null) holder.itemView.requestFocus() else focusFirstTile()
        }
    }

    private fun showGridMenu(app: AppInfo) {
        val items = buildList {
            add(Sheet.Item(getString(R.string.action_open), R.drawable.ic_open) {
                Launch.app(this@HomeActivity, app)
            })
            add(Sheet.Item(getString(R.string.action_add_favourite), R.drawable.ic_star) {
                prefs.addFavourite(app.id)
            })
            add(Sheet.Item(getString(R.string.action_hide), R.drawable.ic_hide) {
                prefs.toggleHidden(app.packageName)
            })
            add(Sheet.Item(getString(R.string.action_app_info), R.drawable.ic_info) {
                Launch.appDetails(this@HomeActivity, app.packageName)
            })
            if (!app.isSystem) {
                add(Sheet.Item(getString(R.string.action_uninstall), R.drawable.ic_delete) {
                    Launch.uninstall(this@HomeActivity, app.packageName)
                })
            }
        }
        Sheet.show(this, app.label, app.packageName, items)
    }

    private fun setUpPill() {
        statusPill = StatusPill(
            clockView = binding.clock,
            dateView = binding.date,
            weatherIcon = binding.weatherIcon,
            weatherTemp = binding.weatherTemp,
            scope = lifecycleScope,
            onTick = ::applyNight,
        )
    }

    private fun setUpButtons() {
        binding.btnSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        binding.btnAllApps.setOnClickListener {
            startActivity(Intent(this, AllAppsActivity::class.java))
        }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnNextArt.setOnClickListener {
            if (!prefs.galleryStyle) prefs.galleryStyle = true
            loadWallpaper(next = true)
        }
        binding.btnScreensaver.setOnClickListener { Launch.screensaverNow(this) }
        binding.btnRefresh.setOnClickListener {
            repository.refresh()
            statusPill?.refreshWeather()
            loadWallpaper()
        }
        binding.btnHideUi.setOnClickListener { setUiHidden(true) }
    }

    private fun setUpQuickPanel() {
        binding.pillStyle.setUp(R.drawable.ic_palette, R.string.pill_style) {
            cycleBackground()
            loadWallpaper()
            // Classic collapses the panel, taking this pill with it.
            if (!prefs.galleryStyle) focusFirstTile()
        }
        binding.pillClock.setUp(R.drawable.ic_clock, R.string.pill_clock) {
            prefs.use24hClock = !prefs.use24hClock
            statusPill?.renderTime()
        }
        binding.pillWeather.setUp(R.drawable.ic_weather_partly_cloudy, R.string.pill_weather) {
            if (!prefs.hasWeatherLocation) {
                // No forecast without a city, and choosing one needs the keyboard.
                startActivity(Intent(this, SettingsActivity::class.java))
            } else {
                // Asking for the forecast implies wanting the weather shown.
                if (!prefs.weatherEnabled) {
                    prefs.weatherEnabled = true
                    statusPill?.refreshWeather()
                }
                ForecastSheet.show(this)
            }
        }
        binding.pillProfile.setUp(R.drawable.ic_person, R.string.pill_profile) {
            startActivity(Intent(this, ProfilesActivity::class.java))
        }

        // Collapsed, the panel is just its two small buttons; reaching either with
        // the remote unfolds the rest, leaving it folds it away again.
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            val inside = newFocus != null && isInside(newFocus, binding.quickPanel)
            if (inside != panelExpanded) {
                panelExpanded = inside
                renderQuickPanel(animate = true)
            }
        }

        volume = Volume(this)
        binding.volumePill.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val up = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_LEFT -> false
                else -> return@setOnKeyListener false
            }
            volume.step(up)
            renderVolume()
            true
        }
        binding.volumePill.setOnClickListener {
            volume.step(up = true)
            renderVolume()
        }

    }

    /** Paintings → Nature → Space → Mix → Classic → Paintings. */
    private fun cycleBackground() {
        if (!prefs.galleryStyle) {
            prefs.imageSource = ImageSource.PAINTINGS.key
            prefs.galleryStyle = true
            return
        }
        val sources = ImageSource.entries
        val next = sources.indexOf(ImageSource.of(prefs.imageSource)) + 1
        if (next >= sources.size) {
            prefs.galleryStyle = false
        } else {
            prefs.imageSource = sources[next].key
        }
    }

    private fun ViewQuickPillBinding.setUp(
        @DrawableRes icon: Int,
        @StringRes title: Int,
        onClick: () -> Unit,
    ) {
        this.icon.setImageResource(icon)
        this.title.setText(title)
        root.contentDescription = root.context.getString(title)
        root.setOnClickListener { onClick() }
    }

    private fun isInside(view: View, ancestor: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun renderQuickPanel(animate: Boolean = false) {
        binding.pillStyle.value.setText(
            if (prefs.galleryStyle) ImageSource.of(prefs.imageSource).labelRes
            else R.string.pill_style_classic
        )
        binding.pillClock.value.setText(
            if (prefs.use24hClock) R.string.pill_clock_24 else R.string.pill_clock_12
        )
        binding.pillWeather.value.text = when {
            !prefs.hasWeatherLocation -> getString(R.string.settings_weather_city_none)
            prefs.weatherEnabled -> prefs.weatherCity
            else -> getString(R.string.off)
        }
        binding.pillProfile.value.text = prefs.currentProfile.name

        // Folded (or classic style): only the first row, all apps and settings.
        val open = prefs.galleryStyle && panelExpanded
        for (i in 1 until binding.quickPanel.childCount) {
            val child = binding.quickPanel.getChildAt(i)
            val wasOpen = child.visibility == View.VISIBLE
            child.visibility = if (open) View.VISIBLE else View.GONE
            if (open && !wasOpen && animate) {
                child.alpha = 0f
                child.animate().alpha(1f).setDuration(PANEL_FADE_MS).start()
            }
        }
        if (open) renderVolume()
    }

    private fun renderVolume() {
        if (!volume.adjustable) {
            binding.volumePill.visibility = View.GONE
            return
        }
        binding.volumePill.visibility = View.VISIBLE
        val max = volume.max
        val level = volume.current
        binding.volumeValue.text = level.toString()
        binding.volumeFill.background.setLevel(level * MAX_DRAWABLE_LEVEL / max)
    }

    private fun setUiHidden(hidden: Boolean) {
        if (hidden && gridMode) setGridMode(false, animate = false)
        uiHidden = hidden
        val visibility = if (hidden) View.GONE else View.VISIBLE
        binding.clockBlock.visibility = visibility
        binding.rowContainer.visibility = visibility
        binding.scrimTop.visibility = visibility
        binding.scrim.visibility = visibility
        binding.quickPanel.visibility = visibility
        binding.homeGrid.visibility = if (hidden || gridApps.isEmpty()) View.GONE else View.VISIBLE
        binding.hiddenHint.visibility = if (hidden) View.VISIBLE else View.GONE
        if (!hidden) focusFirstTile()
    }

    private fun scheduleIdleHide() {
        idleHandler.removeCallbacks(idleHide)
        if (prefs.autoHideUi) idleHandler.postDelayed(idleHide, IDLE_HIDE_MS)
    }

    override fun onResume() {
        super.onResume()
        scheduleIdleHide()
    }

    override fun onPause() {
        idleHandler.removeCallbacks(idleHide)
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        scheduleIdleHide()
        if (movingId != null && handleMoveKey(event)) return true
        // While only the painting shows, the first key press brings the UI back
        // and is not passed on, so it cannot also launch whatever had focus.
        if (uiHidden && event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_HOME
        ) {
            setUiHidden(false)
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !gridMode &&
                binding.favouritesRow.findContainingItemView(focused) != null && gridApps.isNotEmpty()
            ) {
                enterGrid(focused)
                return true
            }
            if (focused != null && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && gridMode) {
                val position = binding.homeGrid.findContainingViewHolder(focused)?.bindingAdapterPosition
                if (position != null && position in 0 until GRID_COLUMNS) {
                    exitGrid()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(repository.apps, prefs.changes()) { apps, _ -> apps }
                    .collect { apps -> render(apps) }
            }
        }
    }

    private fun render(apps: List<AppInfo>) {
        if (apps.isEmpty()) return

        val ids = prefs.favourites.ifEmpty { seedFavourites(apps) }.let { putStreamingFirst(it, apps) }
        favouriteApps = repository.resolve(ids)

        adapter.favourites = favouriteApps.map { it.id }.toSet()
        adapter.submitList(favouriteApps) {
            val moving = movingId
            if (moving != null) {
                keepInView(moving)
            } else if (binding.favouritesRow.findFocus() == null && currentFocus == null) {
                focusFirstTile()
            }
        }

        val onDock = favouriteApps.map { it.id }.toSet()
        val hidden = prefs.hidden
        gridApps = apps.filter {
            it.id !in onDock && it.packageName !in hidden && it.packageName != packageName
        }
        gridAdapter.favourites = onDock
        gridAdapter.submitList(gridApps) {
            // The focused app may just have moved to the dock or been hidden.
            if (gridMode && currentFocus == null) {
                if (gridApps.isEmpty()) {
                    exitGrid()
                } else {
                    binding.homeGrid.findViewHolderForAdapterPosition(GRID_HEADER)?.itemView?.requestFocus()
                }
            }
        }
        if (!uiHidden) {
            binding.homeGrid.visibility = if (gridApps.isEmpty()) View.GONE else View.VISIBLE
        }

        val empty = favouriteApps.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.favouritesRow.visibility = if (empty) View.INVISIBLE else View.VISIBLE
        if (!uiHidden) {
            binding.clockBlock.visibility = if (prefs.showStatusPill) View.VISIBLE else View.GONE
        }
        renderQuickPanel()
    }

    /**
     * First run has nothing to show, so the row is seeded with the TV apps already
     * on the box. Persisted immediately, which makes it a starting point the user
     * edits rather than a list that reshuffles itself on every install.
     */
    private fun seedFavourites(apps: List<AppInfo>): List<String> {
        if (prefs.onboardingDone) return emptyList()
        val seed = DockSeeder.initial(apps)
        prefs.favourites = seed
        prefs.onboardingDone = true
        prefs.dockStreamingDone = true
        return seed
    }

    /**
     * Earlier versions seeded the dock alphabetically, which left Netflix or
     * Prime Video down in the grid. Once per profile, the installed streaming
     * apps move to the front; after that the dock is the user's to arrange.
     */
    private fun putStreamingFirst(ids: List<String>, apps: List<AppInfo>): List<String> {
        if (prefs.dockStreamingDone) return ids
        val updated = DockSeeder.withStreamingFirst(ids, apps)
        prefs.dockStreamingDone = true
        if (updated != ids) prefs.favourites = updated
        return updated
    }

    private fun showTileMenu(app: AppInfo) {
        val index = favouriteApps.indexOfFirst { it.id == app.id }
        val items = buildList {
            add(Sheet.Item(getString(R.string.action_open), R.drawable.ic_open) {
                Launch.app(this@HomeActivity, app)
            })
            if (favouriteApps.size > 1 && index >= 0) {
                add(Sheet.Item(getString(R.string.action_move), R.drawable.ic_chevron_right) {
                    startMove(app)
                })
            }
            add(Sheet.Item(getString(R.string.action_remove_favourite), R.drawable.ic_star_border) {
                prefs.removeFavourite(app.id)
            })
            add(Sheet.Item(getString(R.string.action_app_info), R.drawable.ic_info) {
                Launch.appDetails(this@HomeActivity, app.packageName)
            })
        }
        Sheet.show(this, app.label, app.packageName, items)
    }

    /**
     * Move mode: the tile keeps focus and each left/right swaps it with its
     * neighbour. ListAdapter reports the swap as a move, so the same view holder
     * (and therefore focus) travels with the app; nothing else is re-bound.
     */
    private fun startMove(app: AppInfo) {
        movingId = app.id
        binding.moveHint.visibility = View.VISIBLE
        binding.favouritesRow.post {
            val position = favouriteApps.indexOfFirst { it.id == app.id }
            binding.favouritesRow.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
        }
    }

    /** Focus does not change while moving, so the row has to be asked to follow. */
    private fun keepInView(id: String) {
        val row = binding.favouritesRow
        val position = favouriteApps.indexOfFirst { it.id == id }
        val child = row.findViewHolderForAdapterPosition(position)?.itemView ?: return
        row.layoutManager?.requestChildRectangleOnScreen(row, child, android.graphics.Rect(), false)
        if (!child.isFocused) child.requestFocus()
    }

    private fun endMove() {
        movingId = null
        binding.moveHint.visibility = View.GONE
    }

    /** Handles keys while moving; true when the key was used. */
    private fun handleMoveKey(event: KeyEvent): Boolean {
        val id = movingId ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> prefs.moveFavourite(id, -1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> prefs.moveFavourite(id, 1)
            // Anything else confirms: OK, Back, up, down, menu.
            else -> endMove()
        }
        return true
    }

    private fun focusFirstTile() {
        binding.favouritesRow.post {
            val holder = binding.favouritesRow.findViewHolderForAdapterPosition(0)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else {
                binding.btnAllApps.requestFocus()
            }
        }
    }

    /**
     * Gallery: the last painting goes up at once from disk, then today's replaces
     * it if it differs. Any failure leaves whatever is on screen, and with nothing
     * cached the vector wallpaper stands in, so the home screen is never black.
     */
    private fun loadWallpaper(next: Boolean = false) {
        wallpaperJob?.cancel()
        wallpaperJob = lifecycleScope.launch {
            val width = binding.root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val height = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

            if (!prefs.galleryStyle) {
                shownArtworkId = null
                binding.artCredit.visibility = View.GONE
                setFireplace(false)
                setWallpaper(Wallpapers.load(this@HomeActivity, width, height))
                return@launch
            }

            if (isFireplace()) {
                shownArtworkId = null
                binding.artCredit.visibility = View.GONE
                // The still frame shows at once and gives the glass its warm tint;
                // the video covers it as soon as it starts.
                setWallpaper(androidx.core.content.ContextCompat.getDrawable(this@HomeActivity, R.drawable.fireplace_poster))
                setFireplace(true)
                return@launch
            }
            setFireplace(false)

            if (shownArtworkId == null) {
                val cached = Artworks.cached(this@HomeActivity)
                if (cached == null || !showArtwork(cached, width, height)) {
                    setWallpaper(Wallpapers.load(this@HomeActivity, width, height))
                }
            }

            val fresh = if (next) Artworks.next(this@HomeActivity) else Artworks.today(this@HomeActivity)
            if (fresh != null && fresh.artwork.key != shownArtworkId) {
                showArtwork(fresh, width, height)
            }
            // Builds up the screensaver slideshow and makes "next" instant.
            Artworks.prefetch(this@HomeActivity)
        }
    }

    private suspend fun setWallpaper(drawable: android.graphics.drawable.Drawable?) {
        binding.wallpaper.setImageDrawable(drawable)
        val night = isNight()
        val color = withContext(Dispatchers.Default) { Accent.from(drawable, night) } ?: return
        animateAccent(color)
    }

    /** Fades the glass surfaces to [to], so a new picture does not snap the UI. */
    private fun animateAccent(to: Int) {
        val from = accent ?: to
        accent = to
        accentAnimator?.cancel()
        accentAnimator = android.animation.ValueAnimator.ofArgb(from, to).apply {
            duration = ACCENT_FADE_MS
            addUpdateListener { tintGlass(it.animatedValue as Int) }
            start()
        }
    }

    private fun tintGlass(color: Int) {
        (binding.rowContainer.background.mutate() as? android.graphics.drawable.GradientDrawable)
            ?.setColor(Accent.withAlpha(color, DOCK_ALPHA))
        // Focused controls stay white; resting ones take the tint.
        val tint = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(android.graphics.Color.WHITE, Accent.withAlpha(color, CONTROL_ALPHA)),
        )
        listOf(
            binding.btnSearch, binding.btnAllApps, binding.btnSettings,
            binding.pillStyle.root, binding.pillClock.root, binding.pillWeather.root, binding.pillProfile.root,
            binding.btnNextArt, binding.btnScreensaver, binding.btnRefresh, binding.btnHideUi,
            binding.volumePill, binding.moveHint,
        ).forEach { it.backgroundTintList = tint }
    }

    private fun isNight(): Boolean {
        if (!prefs.nightMode) return false
        val hour = java.time.LocalTime.now().hour
        return hour >= NIGHT_FROM || hour < NIGHT_UNTIL
    }

    /** How much the background is dimmed at rest: a little at night, not at all by day. */
    private fun baseDim(): Float = if (isNight()) NIGHT_DIM else 0f

    /** Applies or lifts night dimming; called on start and on every minute tick. */
    private fun applyNight() {
        if (!gridMode) {
            binding.dimLayer.animate().cancel()
            binding.dimLayer.animate().alpha(baseDim()).setDuration(ACCENT_FADE_MS).start()
        }
        val alpha = if (isNight()) NIGHT_UI_ALPHA else 1f
        listOf(binding.clockBlock, binding.quickPanel, binding.rowContainer, binding.artCredit, binding.homeGrid)
            .forEach { it.alpha = alpha }
    }

    private suspend fun showArtwork(displayed: DisplayedArtwork, width: Int, height: Int): Boolean {
        val bitmap = withContext(Dispatchers.IO) {
            Wallpapers.decodeSampled(displayed.file.absolutePath, width, height)
        } ?: return false
        setWallpaper(BitmapDrawable(resources, bitmap))
        shownArtworkId = displayed.artwork.key
        binding.artTitle.text = displayed.artwork.title
        binding.artArtist.text = displayed.artwork.credit
        binding.artArtist.visibility = if (displayed.artwork.credit.isBlank()) View.GONE else View.VISIBLE
        binding.artCredit.visibility = View.VISIBLE
        return true
    }

    /**
     * Where HOME cannot be reassigned (Free Player), the remote keeps opening the
     * stock launcher until the accessibility service is on. Say so once per run
     * rather than leaving the user to wonder why the button "does not work".
     */
    private fun maybePromptHomeButton(): Boolean {
        if (homeButtonPrompted) return false
        if (HomeButtonService.isDefaultHome(this) || HomeButtonService.isEnabled(this)) return false
        homeButtonPrompted = true
        Sheet.show(
            this,
            getString(R.string.home_button_prompt_title),
            items = listOf(
                Sheet.Item(getString(R.string.home_button_prompt_enable), R.drawable.ic_home) {
                    Launch.accessibilitySettings(this)
                },
                Sheet.Item(getString(R.string.home_button_prompt_later)) { },
            ),
        )
        return true
    }

    /** Throttled inside [Updater.check], so calling it on every return home is cheap. */
    private fun maybeOfferUpdate() {
        lifecycleScope.launch {
            val release = Updater.check(this@HomeActivity) ?: return@launch
            UpdatePrompt.show(this@HomeActivity, release)
        }
    }

    override fun onStart() {
        super.onStart()
        Season.apply(prefs)
        updateSnow()
        applyNight()
        if (ProfilePrompt.consume(this)) {
            // Prompts wait: they will show when the picker returns here.
            startActivity(Intent(this, ProfilesActivity::class.java))
        } else if (!maybePromptHomeButton()) {
            // One sheet at a time: the update can wait for the next return home.
            maybeOfferUpdate()
        }
        loadWallpaper()
        statusPill?.start()
        // Catches installs that happened while the launcher was in the background,
        // and any package broadcast the system dropped under memory pressure.
        repository.refresh()
    }

    /** Snow only in season, only if wanted, and only while the home screen is visible. */
    private fun isFireplace(): Boolean =
        prefs.galleryStyle && ImageSource.of(prefs.imageSource) == ImageSource.FIREPLACE

    /** Starts or stops the fire: the video, its crackle, and no snow in front of it. */
    private fun setFireplace(on: Boolean) {
        if (on) {
            binding.fireplace.visibility = View.VISIBLE
            // The real video brings its own recorded crackle; the synthesised one
            // only stands in when the rendered loop plays instead.
            binding.fireplace.onFallback = { if (prefs.fireSound) fireSound.start() }
            binding.fireplace.onRealVideo = {
                binding.artTitle.setText(R.string.fire_real_title)
                binding.artArtist.setText(R.string.fire_real_credit)
                binding.artArtist.visibility = View.VISIBLE
                binding.artCredit.visibility = View.VISIBLE
            }
            fireSound.stop()
            binding.fireplace.start(withSound = prefs.fireSound)
        } else {
            binding.fireplace.stop()
            binding.fireplace.visibility = View.GONE
            fireSound.stop()
        }
        updateSnow()
    }

    private fun updateSnow() {
        val on = prefs.snowEnabled && Season.isChristmas() && !isFireplace()
        binding.snow.visibility = if (on) View.VISIBLE else View.GONE
        if (on) binding.snow.start() else binding.snow.stop()
    }

    override fun onStop() {
        binding.snow.stop()
        // Silence and stop decoding the moment another app or the screensaver is in front.
        binding.fireplace.stop()
        fireSound.stop()
        statusPill?.stop()
        super.onStop()
    }

    /**
     * Pressing HOME while already home. The expectation is "put everything back",
     * not "do nothing".
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (uiHidden) setUiHidden(false)
        if (movingId != null) endMove()
        if (gridMode) setGridMode(false)
        binding.homeGrid.scrollToPosition(0)
        binding.favouritesRow.stopScroll()
        binding.favouritesRow.scrollToPosition(0)
        focusFirstTile()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Remotes with a search or microphone-less search key open app search.
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            startActivity(Intent(this, SearchActivity::class.java))
            return true
        }
        // Many TV remotes have a dedicated menu key; treat it as a long press on
        // whatever tile is focused.
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            val focused = currentFocus ?: return super.onKeyDown(keyCode, event)
            val gridPosition = binding.homeGrid.findContainingViewHolder(focused)?.bindingAdapterPosition
            if (gridPosition != null && gridPosition in gridApps.indices) {
                showGridMenu(gridApps[gridPosition])
                return true
            }
            val position = binding.favouritesRow.findContainingViewHolder(focused)
                ?.bindingAdapterPosition
                ?: return super.onKeyDown(keyCode, event)
            if (position != RecyclerView.NO_POSITION && position < favouriteApps.size) {
                showTileMenu(favouriteApps[position])
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val HEALTHY_AFTER_MS = 10_000L
        private const val MAX_DRAWABLE_LEVEL = 10_000
        private const val GRID_COLUMNS = 5
        private const val PANEL_FADE_MS = 150L
        private const val IDLE_HIDE_MS = 60_000L
        /** The "All apps" title occupies adapter position 0 of the grid. */
        private const val GRID_HEADER = 1
        private const val GRID_DIM = 0.6f
        private const val NIGHT_DIM = 0.35f
        private const val NIGHT_UI_ALPHA = 0.8f
        private const val NIGHT_FROM = 21
        private const val NIGHT_UNTIL = 7
        private const val ACCENT_FADE_MS = 600L
        private const val DOCK_ALPHA = 0x66
        private const val CONTROL_ALPHA = 0x80
        private const val SLIDE_MS = 320L
        private val SLIDE_INTERPOLATOR = DecelerateInterpolator(2f)

        /** Per process: the prompt comes back after a reboot until the service is on. */
        private var homeButtonPrompted = false
    }
}

/** The "All apps" title above the grid; never focusable. */
private class GridHeaderAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(
            android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_grid_header, parent, false)
        ) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

    override fun getItemCount(): Int = 1
}
