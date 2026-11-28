package mini.read

import android.Manifest
import android.animation.ArgbEvaluator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Editable
import android.text.TextWatcher
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import mini.ui.MiniButtonStyle
import mini.ui.MiniStatus
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.roundToInt

private data class LoadedWindow(
    val currentStart: Long, val starts: List<Long>, val pages: List<Page>,
    val jumpByte: Long?, val jumpSourceOffset: Int?,
)
private data class ReaderAnchor(val pageStart: Long, val charactersIntoPage: Int, val exactByte: Long?, val atEnd: Boolean)
private data class ProgressJump(val index: Utf8CharacterIndex, val character: Long)
private data class CachedCharacterIndex(val file: File, val modified: Long, val index: Utf8CharacterIndex)
private class ActionProgress(val index: Utf8CharacterIndex, val value: TextView, position: Long) {
    val crown = ReadingProgress.Crown()
    var position = position
    var adjusted = false
}

class MainActivity : Activity() {
    private enum class Screen { DIRECTORY, SETTINGS, READER, ACTIONS }
    private enum class ActionOrigin { DIRECTORY, READER, EDITOR }

    private lateinit var root: SwipeFrameLayout
    private lateinit var prefs: SharedPreferences
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var screen = Screen.DIRECTORY
    private var actionOrigin = ActionOrigin.READER
    private var readerGeneration = 0L
    private var darkMode = true
    private var activeFile: File? = null
    private var activeReader: FilePageReader? = null
    private var activeExternal = false
    private var externalSource: Uri? = null
    private var externalName = "document.txt"
    private var externalTemp: File? = null
    private var readerScroll: ScrollView? = null
    private var editorScroll: ScrollView? = null
    private var readerText: TextView? = null
    private var readerPageColumn: LinearLayout? = null
    private var loadedPages = mutableListOf<Page>()
    private var characterIndex: CachedCharacterIndex? = null
    private var progressTask: Future<*>? = null
    private var actionProgress: ActionProgress? = null
    private var readerJumpByte: Long? = null
    private var currentPageStart = 0L
    private var currentPageNext = 0L
    private var pageStarts = mutableListOf<Long>()
    private var editor: EditText? = null
    private var editorMode = false
    private var crownRemainder = 0f
    private var loading = false
    private var fileOperationRunning = false
    private var programmaticPageChange = false
    private var awaitingStorageSettings = false
    private var immersiveReader = false
    private var activityDownX = 0f
    private var activityDownY = 0f
    private var activityTrackingSwipe = false
    private var activitySwipeHandled = false
    private var activitySwipeEligible = false
    private var activityDownGeneration = 0L
    private var readerTouchDownX = 0f
    private var readerTouchDownY = 0f
    private var editorDraft = ""
    private var editorCursor = 0
    private var restoreSavedPosition = false

    private val storageRequestCode = 41
    private val importRequestCode = 42

    private lateinit var ui: MiniReadUi
    private val colors get() = ui.tokens.colors

    private val rootDirectory: File
        get() = File(Environment.getExternalStorageDirectory(), getString(R.string.library_directory))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("miniread", MODE_PRIVATE)
        darkMode = prefs.getBoolean("dark_mode", true)
        ui = MiniReadUi(this, darkMode)
        root = SwipeFrameLayout(this) { direction ->
            if (direction > 0) navigateBack() else navigateForward()
        }
        root.setBackgroundColor(colors.background)
        setContentView(root)
        applySystemTheme()
        handleIntent(intent)
        ensureStorageAndShowDirectory()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleIntent(intent)
    }

    override fun onDestroy() {
        clearActionProgress()
        executor.shutdownNow()
        activeReader?.close()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (awaitingStorageSettings) {
            awaitingStorageSettings = false
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
                rootDirectory.mkdirs()
                if (!activeExternal) showDirectory()
            } else if (!activeExternal) {
                showPermissionMessage()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && immersiveReader) setSystemBarsHidden(true)
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
    }

    override fun onBackPressed() {
        navigateBack()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (fileOperationRunning) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activityDownX = event.x
                activityDownY = event.y
                activityDownGeneration = readerGeneration
                activityTrackingSwipe = false
                activitySwipeHandled = false
                activitySwipeEligible = editorMode || !isTouchOnInteractiveView(root, event.rawX, event.rawY)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!activitySwipeHandled && activitySwipeEligible) {
                    val dx = event.x - activityDownX
                    val dy = event.y - activityDownY
                    val minMove = if (screen == Screen.DIRECTORY) 24.dp() else 32.dp()
                    if (abs(dx) > minMove && abs(dx) > abs(dy) * 1.1f) {
                        activityTrackingSwipe = true
                        activitySwipeHandled = true
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                }
                if (activitySwipeHandled) return true
            }
            MotionEvent.ACTION_UP -> {
                if (activityTrackingSwipe && activitySwipeHandled) {
                    val dx = event.x - activityDownX
                    activityTrackingSwipe = false
                    activitySwipeHandled = false
                    activitySwipeEligible = false
                    val minRelease = if (screen == Screen.DIRECTORY) 40.dp() else 52.dp()
                    if (abs(dx) > minRelease) routeHorizontalSwipe(if (dx > 0f) 1 else -1)
                    return true
                }
                if (editorMode && screen == Screen.READER) {
                    val dx = event.x - activityDownX
                    val dy = event.y - activityDownY
                    if (abs(dx) > 52.dp() && abs(dx) > abs(dy) * 1.1f) {
                        routeHorizontalSwipe(if (dx > 0f) 1 else -1)
                        return true
                    }
                }
                if (screen == Screen.READER && !editorMode &&
                    activityDownGeneration == readerGeneration) {
                    saveProgress()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                val wasTracking = activitySwipeHandled
                activityTrackingSwipe = false
                activitySwipeHandled = false
                activitySwipeEligible = false
                if (wasTracking) return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun isTouchOnInteractiveView(view: View, rawX: Float, rawY: Float): Boolean {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val inside = rawX >= location[0] && rawX < location[0] + view.width &&
            rawY >= location[1] && rawY < location[1] + view.height
        if (!inside) return false
        if (view is ViewGroup) {
            for (index in view.childCount - 1 downTo 0) {
                if (isTouchOnInteractiveView(view.getChildAt(index), rawX, rawY)) return true
            }
            // A document row is a clickable container, but its horizontal gesture
            // should still be available. Leaf controls remain protected above.
            return false
        }
        if (view !== root && !isReaderContentView(view) &&
            (view.isClickable || view is SeekBar || view is EditText)
        ) return true
        return false
    }

    private fun isReaderContentView(view: View): Boolean {
        if (screen != Screen.READER || editorMode) return false
        var current: View? = view
        while (current != null) {
            if (current === readerPageColumn) return true
            current = current.parent as? View
        }
        return false
    }

    private fun routeHorizontalSwipe(direction: Int) {
        if (fileOperationRunning) return
        if (editorMode && screen == Screen.READER) {
            if (direction < 0) showActions(ActionOrigin.EDITOR) else finishEditingToDirectory()
            return
        }
        if (direction > 0) navigateBack() else navigateForward()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            var delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (delta == 0f) delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta == 0f) delta = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            if (delta.isFinite() && delta != 0f) {
                val setting = prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8)
                val progress = actionProgress
                if (screen == Screen.ACTIONS && progress != null) {
                    val total = progress.index.totalCharacters
                    val percent = ReadingProgress.percent(progress.position, total)
                    val next = progress.crown.step(delta, setting, percent)
                    if (next != percent) {
                        progress.position = ReadingProgress.character(next, total)
                        progress.adjusted = true
                        renderActionProgress(progress)
                    }
                    return true
                }
                val sensitivity = setting.toFloat()
                crownRemainder += delta
                val pixels = (crownRemainder * sensitivity).roundToInt()
                if (pixels != 0) {
                    crownRemainder -= pixels / sensitivity
                    val target = when (screen) {
                        Screen.READER -> if (editorMode) editorScroll else readerScroll
                        else -> findScrollView(root)
                    }
                    target?.scrollBy(0, -pixels)
                    if (!editorMode && screen == Screen.READER && target === readerScroll) {
                        val scroll = readerScroll
                        val child = scroll?.getChildAt(0)
                        val range = (child?.height ?: 0) - (scroll?.height ?: 0)
                        if (pixels > 0 && scroll != null && scroll.scrollY <= 0) {
                            loadPreviousPageIfNeeded()
                        } else if (pixels < 0 && scroll != null && scroll.scrollY >= range) {
                            loadNextPageIfNeeded()
                        }
                    }
                }
                // Consume REL_WHEEL to avoid OPPO's incompatible RSB dispatch path.
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == storageRequestCode) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                rootDirectory.mkdirs()
                showDirectory()
            } else {
                showPermissionMessage()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == importRequestCode && resultCode == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
                // A one-shot grant is sufficient for this copy operation.
            }
            copyUriToLibrary(uri)
        }
    }

    private fun handleIntent(incoming: Intent) {
        if (incoming.action == Intent.ACTION_VIEW && incoming.data != null) {
            activeExternal = true
            externalSource = incoming.data
            externalName = queryDisplayName(incoming.data!!) ?: "document.txt"
            openExternalDocument(incoming.data!!)
        }
    }

    private fun ensureStorageAndShowDirectory() {
        if (activeExternal) return
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            awaitingStorageSettings = true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                awaitingStorageSettings = false
                showPermissionMessage()
            }
            return
        }
        if (Build.VERSION.SDK_INT <= 28) {
            val missing = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), storageRequestCode)
                return
            }
        }
        if (!rootDirectory.exists() && !rootDirectory.mkdirs()) {
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    showPermissionMessage()
                }
            } else {
                showPermissionMessage()
            }
        }
        if (activeExternal && externalTemp == null) return
        showDirectory()
    }

    private fun showPermissionMessage() {
        val open = ui.components.button(getString(R.string.settings)) {
            if (Build.VERSION.SDK_INT >= 30) {
                awaitingStorageSettings = true
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    awaitingStorageSettings = false
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            } else {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        val body = ui.components.status(MiniStatus.ERROR, getString(R.string.permission_needed), action = open)
        mountPage(ui.scrollPage(getString(R.string.app_name), body))
    }

    private fun showDirectory() {
        clearActionProgress()
        characterIndex = null
        readerJumpByte = null
        screen = Screen.DIRECTORY
        actionOrigin = ActionOrigin.DIRECTORY
        readerGeneration++
        loading = false
        activeReader?.close()
        activeReader = null
        activeFile = null
        readerScroll = null
        readerText = null
        editorScroll = null
        immersiveReader = false
        setSystemBarsHidden(false)
        editorMode = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val page = ui.components.page()
        val toolbar = LinearLayout(ui.widgetContext).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(ui.widgetContext).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            setTextColor(colors.onBackground)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumHeight = ui.tokens.dimensions.touchMin.dp()
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = getString(R.string.exit_app)
            isFocusable = true
            setOnClickListener { finish() }
        }
        toolbar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val settings = ui.components.iconButton(
            getDrawable(R.drawable.ic_settings)!!,
            getString(R.string.settings),
        ) { showSettings() }
        toolbar.addView(settings, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = ui.tokens.dimensions.spaceXs.dp()
        })
        ui.addRow(page, toolbar)

        val list = ui.column()
        val files = libraryFiles()
        if (files.isEmpty()) {
            ui.addRow(list, ui.components.status(
                MiniStatus.EMPTY, getString(R.string.empty), getString(R.string.no_documents),
            ))
        } else {
            files.forEach { file -> ui.addRow(list, documentRow(file)) }
        }
        page.addView(ui.scroll(list), LinearLayout.LayoutParams(-1, 0, 1f))
        mountPage(page)
    }

    private fun showSettings(scrollY: Int = 0) {
        screen = Screen.SETTINGS
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val components = ui.components
        ui.addRow(body, components.button(getString(R.string.import_document)) { launchImporter() })
        ui.addRow(body, components.button(getString(R.string.new_document), MiniButtonStyle.SECONDARY) { createNewDocument() })
        ui.addRow(body, components.seekRow(
            getString(R.string.font_label), 0..12, prefs.getInt("font_size", 4),
            valueText = { fontSizeSp(it).toInt().toString() },
        ) { prefs.edit().putInt("font_size", it).apply() })
        ui.addRow(body, components.seekRow(
            getString(R.string.crown_sensitivity), 1..8, prefs.getInt("crown_sensitivity", 4),
        ) { prefs.edit().putInt("crown_sensitivity", it).apply() })

        val themeRow = LinearLayout(ui.widgetContext)
        listOf(true to R.string.dark_mode, false to R.string.light_mode).forEach { (isDark, label) ->
            val selected = darkMode == isDark
            val style = if (selected) MiniButtonStyle.PRIMARY else MiniButtonStyle.SECONDARY
            val button = components.button(getString(label), style) { setDarkMode(isDark) }.apply {
                isSelected = selected
            }
            themeRow.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (!isDark) marginStart = ui.tokens.dimensions.spaceXs.dp()
            })
        }
        ui.addRow(body, themeRow)
        val page = ui.scrollPage(getString(R.string.settings), body)
        mountPage(page)
        if (scrollY > 0) findScrollView(page)?.let { scroll -> scroll.post { scroll.scrollTo(0, scrollY) } }
    }

    private fun setDarkMode(value: Boolean) {
        if (darkMode == value) return
        val settingsScrollY = if (screen == Screen.SETTINGS) findScrollView(root)?.scrollY ?: 0 else 0
        darkMode = value
        prefs.edit().putBoolean("dark_mode", value).apply()
        ui = MiniReadUi(this, value)
        root.setBackgroundColor(colors.background)
        applySystemTheme()
        when (screen) {
            Screen.DIRECTORY -> showDirectory()
            Screen.SETTINGS -> showSettings(settingsScrollY)
            Screen.READER -> showReader()
            Screen.ACTIONS -> showActions()
        }
    }

    private fun showReader(jump: ProgressJump? = null, resume: Boolean = true) {
        clearActionProgress()
        if (editorMode) {
            val value = editor?.text?.toString() ?: editorDraft
            val cursor = editor?.selectionStart?.coerceAtLeast(0) ?: editorCursor
            showEditor(value, cursor)
            return
        }
        if (activeFile == null || activeReader == null) {
            showDirectory()
            return
        }
        screen = Screen.READER
        readerGeneration++
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        setSystemBarsHidden(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val scroll = ScrollView(ui.widgetContext)
        scroll.isFillViewport = true
        scroll.setBackgroundColor(colors.background)
        val column = ui.column()
        column.setBackgroundColor(colors.background)
        readerPageColumn = column
        readerJumpByte = null
        scroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (programmaticPageChange || readerScroll !== scroll || screen != Screen.READER) return@setOnScrollChangeListener
            if (scrollY != oldScrollY) readerJumpByte = null
            updateVisiblePage(scrollY)
            val range = (column.height - scroll.height).coerceAtLeast(0)
            if (scrollY > oldScrollY && scrollY >= range - 120.dp()) loadNextPageIfNeeded()
            if (scrollY <= 120.dp() && scrollY < oldScrollY) loadPreviousPageIfNeeded()
            saveProgress()
        }
        scroll.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) saveProgress()
            false
        }
        readerScroll = scroll
        readerText = null
        loadedPages.clear()
        scroll.addView(column, ViewGroup.LayoutParams(-1, -2))
        mountPage(scroll)
        loadInitialReaderWindow(currentPageStart, jump, resume)
    }

    private fun showActions(origin: ActionOrigin? = null) {
        clearActionProgress()
        val fromReader = screen == Screen.READER && !editorMode && origin != ActionOrigin.DIRECTORY
        if (fromReader) saveProgress()
        val anchor = if (fromReader) captureReaderAnchor() else null
        if (origin != null) {
            actionOrigin = origin
        } else if (screen != Screen.ACTIONS) {
            actionOrigin = if (editorMode) ActionOrigin.EDITOR else ActionOrigin.READER
        }
        readerGeneration++
        loading = false
        if (editorMode) {
            editor?.let {
                editorDraft = it.text?.toString().orEmpty()
                editorCursor = it.selectionStart.coerceAtLeast(0)
            }
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        }
        screen = Screen.ACTIONS
        immersiveReader = false
        setSystemBarsHidden(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val body = ui.column()
        val components = ui.components
        val file = activeFile
        val progressSlot = FrameLayout(ui.widgetContext).apply { visibility = View.GONE }
        if (actionOrigin == ActionOrigin.READER && !editorMode && file != null) body.addView(progressSlot)
        if (activeExternal) {
            ui.addRow(body, components.button(getString(R.string.import_to_notes)) { importExternalToLibrary() })
        } else if (editorMode) {
            ui.addRow(body, components.button(getString(R.string.exit_edit)) { finishEditing() })
            ui.addRow(body, components.button(getString(R.string.insert_newline), MiniButtonStyle.SECONDARY) { insertNewline() })
        } else {
            ui.addRow(body, components.button(getString(R.string.rename), MiniButtonStyle.SECONDARY) { showRenameDialog() })
            ui.addRow(body, components.button(getString(R.string.edit)) { beginEditing() })
            ui.addRow(body, components.button(getString(R.string.delete), MiniButtonStyle.DANGER) { confirmDelete() })
        }
        mountPage(ui.scrollPage(activeFile?.let { displayTitle(it) } ?: externalName, body))
        if (file != null && progressSlot.parent === body) prepareActionProgress(file, anchor, progressSlot)
    }

    private fun clearActionProgress() {
        progressTask?.cancel(true)
        progressTask = null
        actionProgress = null
    }

    private fun captureReaderAnchor(): ReaderAnchor {
        val file = activeFile ?: return ReaderAnchor(0L, 0, null, false)
        val exact = readerJumpByte ?: if (loadedPages.isEmpty()) savedJumpByte(file) else null
        val scroll = readerScroll
        val column = readerPageColumn
        if (scroll == null || column == null) return ReaderAnchor(currentPageStart, 0, exact, false)
        val index = loadedPages.indices.firstOrNull { column.getChildAt(it).bottom > scroll.scrollY }
            ?: loadedPages.lastIndex
        val page = loadedPages.getOrNull(index) ?: return ReaderAnchor(currentPageStart, 0, exact, false)
        val view = column.getChildAt(index) as? TextView
        val layout = view?.layout
        val atEnd = scroll.scrollY > 0 && !scroll.canScrollVertically(1) &&
            loadedPages.lastOrNull()?.nextStart == activeReader?.length()
        if (view == null || layout == null) return ReaderAnchor(page.start, 0, exact, atEnd)
        val y = scroll.scrollY - view.top - view.totalPaddingTop
        val displayed = view.text
        val visible = layout.getLineStart(layout.getLineForVertical(y.coerceAtLeast(0)))
        val source = if (file.extension.equals("md", true)) matchingLineOffset(displayed, page.text, visible) else visible
        return ReaderAnchor(page.start, page.text.codePointCount(0, page.text.codePointBoundary(source)), exact, atEnd)
    }

    private fun prepareActionProgress(file: File, anchor: ReaderAnchor?, slot: FrameLayout) {
        val length = file.length()
        if (length <= ReadingProgress.MIN_CHARACTERS) return
        val modified = file.lastModified()
        val generation = readerGeneration
        val cached = characterIndex?.takeIf { it.file == file && it.modified == modified && it.index.byteLength == length }
        val snapshot = anchor ?: ReaderAnchor(currentPageStart, 0, savedJumpByte(file), false)
        progressTask = executor.submit {
            val result = runCatching {
                val index = cached?.index ?: Utf8CharacterIndex.build(file)
                val position = when {
                    index.totalCharacters <= ReadingProgress.MIN_CHARACTERS -> 0L
                    snapshot.exactByte != null -> index.characterAtByte(snapshot.exactByte)
                    snapshot.atEnd -> index.totalCharacters
                    else -> index.characterAtByte(snapshot.pageStart) + snapshot.charactersIntoPage
                }
                index to position.coerceIn(0L, index.totalCharacters)
            }
            mainHandler.post {
                if (isDestroyed || generation != readerGeneration || screen != Screen.ACTIONS ||
                    actionOrigin != ActionOrigin.READER || activeFile != file || !slot.isAttachedToWindow) return@post
                progressTask = null
                val (index, position) = result.getOrNull() ?: return@post
                characterIndex = CachedCharacterIndex(file, modified, index)
                if (index.totalCharacters <= ReadingProgress.MIN_CHARACTERS) return@post
                val body = ui.column().apply {
                    val d = ui.tokens.dimensions
                    setPaddingRelative(0, d.spaceXs.dp(), 0, d.spaceSm.dp())
                }
                val title = TextView(ui.widgetContext).apply {
                    text = getString(R.string.reading_progress)
                    setTextSize(ui.tokens.dimensions.bodySp.toFloat())
                    setTextColor(colors.onBackground)
                    setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                }
                val value = TextView(ui.widgetContext).apply {
                    setTextSize(ui.tokens.dimensions.captionSp.toFloat())
                    setTextColor(colors.accent)
                    fontFeatureSettings = "tnum"
                }
                body.addView(title)
                body.addView(value)
                slot.addView(body)
                val progress = ActionProgress(index, value, position)
                actionProgress = progress
                renderActionProgress(progress)
                slot.visibility = View.VISIBLE
            }
        }
    }

    private fun renderActionProgress(progress: ActionProgress) {
        val total = progress.index.totalCharacters
        progress.value.text = getString(R.string.reading_progress_value,
            ReadingProgress.percent(progress.position, total), progress.position, total)
    }

    private fun beginEditing() {
        val file = activeFile ?: return
        if (fileOperationRunning) return
        if (file.length() > 4_000_000L) {
            toast(getString(R.string.edit_too_large))
            return
        }
        fileOperationRunning = true
        val generation = readerGeneration
        executor.execute {
            val result = runCatching {
                FileInputStream(file).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            mainHandler.post {
                fileOperationRunning = false
                if (isDestroyed || generation != readerGeneration || activeFile != file) return@post
                val content = result.getOrNull()
                if (content == null) {
                    toast(getString(R.string.read_error))
                    return@post
                }
                editorMode = true
                showEditor(content)
            }
        }
    }

    private fun showEditor(content: String, cursorPosition: Int = content.length) {
        clearActionProgress()
        screen = Screen.READER
        readerGeneration++
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        setSystemBarsHidden(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        editorDraft = content
        editorCursor = cursorPosition.coerceIn(0, content.length)
        val field = SwipeEditText(ui.widgetContext) { direction ->
            if (direction < 0) showActions(ActionOrigin.EDITOR) else finishEditingToDirectory()
        }
        field.setText(content)
        field.setTextColor(colors.onBackground)
        field.setHintTextColor(colors.muted)
        field.setTextSize(fontSizeSp())
        field.setLineSpacing(2f, 1.15f)
        field.gravity = Gravity.TOP or Gravity.START
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        field.showSoftInputOnFocus = true
        field.setPadding(8.dp(), 6.dp(), 8.dp(), 8.dp())
        field.background = null
        field.minHeight = resources.displayMetrics.heightPixels
        editor = field
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                editorDraft = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: Editable?) {
                editorCursor = field.selectionStart.coerceAtLeast(0)
            }
        })
        val scroll = ScrollView(ui.widgetContext)
        scroll.isFillViewport = true
        scroll.setBackgroundColor(colors.background)
        scroll.addView(field, ViewGroup.LayoutParams(-1, -2))
        editorScroll = scroll
        mountPage(scroll)
        field.requestFocus()
        field.setSelection(cursorPosition.coerceIn(0, field.length()))
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun finishEditing() = saveEditor(returnToDirectory = false)

    private fun finishEditingToDirectory() = saveEditor(returnToDirectory = true)

    private fun saveEditor(returnToDirectory: Boolean) {
        val file = activeFile ?: return
        if (fileOperationRunning) return
        val value = editor?.text?.toString() ?: editorDraft
        fileOperationRunning = true
        val bytes = value.toByteArray(Charsets.UTF_8)
        executor.execute {
            val atomic = android.util.AtomicFile(file)
            var output: FileOutputStream? = null
            val success = try {
                val stream = atomic.startWrite()
                output = stream
                stream.write(bytes)
                atomic.finishWrite(stream)
                true
            } catch (_: Exception) {
                output?.let { atomic.failWrite(it) }
                false
            }
            mainHandler.post {
                fileOperationRunning = false
                if (!success) {
                    toast(getString(R.string.storage_error))
                    return@post
                }
                editorMode = false
                editor = null
                editorScroll = null
                editorDraft = ""
                editorCursor = 0
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
                if (returnToDirectory) {
                    activeFile = null
                    showDirectory()
                } else {
                    activeReader?.close()
                    activeReader = FilePageReader(file)
                    currentPageStart = 0L
                    currentPageNext = 0L
                    pageStarts.clear()
                    characterIndex = null
                    prefs.edit().remove(progressKey(file)).remove(scrollRatioKey(file))
                        .remove(viewportRatioKey(file)).remove(jumpKey(file)).apply()
                    showReader(resume = false)
                }
            }
        }
    }

    private fun insertNewline() {
        val target = editor ?: return
        val start = target.selectionStart.coerceAtLeast(0)
        target.text?.insert(start, "\n")
        val cursor = (start + 1).coerceAtMost(target.length())
        showEditor(target.text?.toString().orEmpty(), cursor)
    }

    private fun loadInitialReaderWindow(offset: Long, jump: ProgressJump?, resume: Boolean) {
        val file = activeFile ?: return
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        loading = true
        val generation = readerGeneration
        val legacyRatio = if (resume) prefs.getFloat(scrollRatioKey(file), 0f).coerceIn(0f, 1f) else 0f
        val viewportRatio = if (resume) prefs.getFloat(viewportRatioKey(file), -1f) else -1f
        val savedJump = if (resume) savedJumpByte(file) else null
        executor.execute {
            val result = runCatching {
                val target = jump?.let { it.index.byteAtCharacter(it.character) } ?: savedJump
                val length = reader.length()
                val jumpByte = target?.coerceIn(0L, length)
                val indexed = reader.pageStartsUntil((jumpByte ?: offset).coerceAtMost((length - 1).coerceAtLeast(0L)))
                val currentStart = indexed.lastOrNull() ?: 0L
                val starts = indexed.toMutableList()
                val pages = mutableListOf<Page>()
                if (starts.size > 1) pages += reader.readPage(starts[starts.lastIndex - 1])
                var cursor = currentStart
                var count = 0
                while (count < 3 && cursor < reader.length()) {
                    val page = reader.readPage(cursor)
                    pages += page
                    count++
                    if (page.nextStart >= reader.length()) break
                    cursor = page.nextStart
                    starts += cursor
                }
                val sourceOffset = jumpByte?.takeIf { it < length }?.let { reader.sourceOffset(currentStart, it) }
                LoadedWindow(currentStart, starts.distinct().sorted(), pages, jumpByte, sourceOffset)
            }
            mainHandler.post main@{
                if (isDestroyed || generation != readerGeneration || screen != Screen.READER ||
                    editorMode || activeReader !== reader || readerPageColumn !== column) return@main
                val window = result.getOrNull()
                if (window == null) {
                    loading = false
                    toast(getString(R.string.read_error))
                    return@main
                }
                programmaticPageChange = true
                column.removeAllViews()
                pageStarts.clear()
                pageStarts.addAll(window.starts)
                loadedPages.clear()
                window.pages.forEach { page ->
                    loadedPages += page
                    column.addView(createReaderPageView(file, page))
                }
                scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        if (generation != readerGeneration || readerScroll !== scroll) return true
                        val index = loadedPages.indexOfFirst { it.start == window.currentStart }.coerceAtLeast(0)
                        val view = column.getChildAt(index) as? TextView
                        val pageHeight = view?.height ?: 0
                        val legacyRange = (pageHeight - scroll.height).coerceAtLeast(0)
                        val targetY = when {
                            window.jumpByte != null && window.jumpByte == reader.length() -> column.height - scroll.height
                            window.jumpByte == 0L -> 0
                            window.jumpSourceOffset != null && view?.layout != null -> {
                                val page = loadedPages[index]
                                val source = window.jumpSourceOffset.coerceIn(0, page.text.length)
                                val displayed = if (file.extension.equals("md", true))
                                    matchingLineOffset(page.text, view.text, source) else source
                                val line = view.layout.getLineForOffset(view.text.codePointBoundary(displayed))
                                view.top + view.totalPaddingTop + view.layout.getLineTop(line)
                            }
                            else -> (view?.top ?: 0) + if (viewportRatio >= 0f)
                                (pageHeight * viewportRatio.coerceIn(0f, 1f)).roundToInt() else (legacyRange * legacyRatio).roundToInt()
                        }
                        scroll.scrollTo(0, targetY.coerceAtLeast(0))
                        readerJumpByte = window.jumpByte
                        currentPageStart = window.currentStart
                        currentPageNext = loadedPages.getOrNull(index)?.nextStart ?: reader.length()
                        restoreSavedPosition = false
                        loading = false
                        programmaticPageChange = false
                        updateVisiblePage(scroll.scrollY)
                        saveProgress()
                        return true
                    }
                })
            }
        }
    }

    private fun createReaderPageView(file: File, page: Page): TextView {
        return TextView(ui.widgetContext).apply {
            setTextColor(colors.onBackground)
            setTextSize(fontSizeSp())
            setLineSpacing(2f, 1.18f)
            setPadding(8.dp(), 6.dp(), 8.dp(), 8.dp())
            setTextIsSelectable(true)
            setTypeface(Typeface.create("sans", Typeface.NORMAL))
            setLinkTextColor(colors.accent)
            movementMethod = LinkMovementMethod.getInstance()
            text = if (file.extension.equals("md", true)) markdownStyle(page.text) else SpannableStringBuilder(page.text)
        }
    }

    private fun loadNextPageIfNeeded() {
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        val last = loadedPages.lastOrNull() ?: return
        if (last.nextStart >= reader.length() || loading || programmaticPageChange) return
        loading = true
        val generation = readerGeneration
        val file = activeFile ?: return
        executor.execute {
            val result = runCatching { reader.readPage(last.nextStart) }
            mainHandler.post next@{
                if (generation != readerGeneration || screen != Screen.READER || readerPageColumn !== column) return@next
                val page = result.getOrNull()
                if (page == null) {
                    loading = false
                    return@next
                }
                programmaticPageChange = true
                loadedPages += page
                if (!pageStarts.contains(page.start)) pageStarts += page.start
                column.addView(createReaderPageView(file, page))
                column.post layout@{
                    if (generation != readerGeneration || readerScroll !== scroll) return@layout
                    programmaticPageChange = false
                    loading = false
                    updateVisiblePage(scroll.scrollY)
                }
            }
        }
    }

    private fun loadPreviousPageIfNeeded() {
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        val first = loadedPages.firstOrNull() ?: return
        val index = pageStarts.indexOf(first.start)
        if (index <= 0 || loading || programmaticPageChange) return
        val previousStart = pageStarts[index - 1]
        val generation = readerGeneration
        val file = activeFile ?: return
        loading = true
        executor.execute {
            val result = runCatching { reader.readPage(previousStart) }
            mainHandler.post next@{
                if (generation != readerGeneration || screen != Screen.READER || readerPageColumn !== column) return@next
                val page = result.getOrNull()
                if (page == null) {
                    loading = false
                    return@next
                }
                val oldHeight = column.height
                programmaticPageChange = true
                loadedPages.add(0, page)
                column.addView(createReaderPageView(file, page), 0)
                column.post layout@{
                    if (generation != readerGeneration || readerScroll !== scroll) return@layout
                    scroll.scrollBy(0, column.height - oldHeight)
                    programmaticPageChange = false
                    loading = false
                    updateVisiblePage(scroll.scrollY)
                }
            }
        }
    }

    private fun updateVisiblePage(scrollY: Int) {
        val column = readerPageColumn ?: return
        val index = loadedPages.indices.firstOrNull { column.getChildAt(it).bottom > scrollY + 4.dp() }
            ?: (loadedPages.size - 1).coerceAtLeast(0)
        val page = loadedPages.getOrNull(index) ?: return
        currentPageStart = page.start
        currentPageNext = page.nextStart
        readerScroll?.contentDescription = "readerWindow first=${loadedPages.firstOrNull()?.start ?: 0} current=${page.start} last=${loadedPages.lastOrNull()?.start ?: 0} scroll=${readerScroll?.scrollY ?: scrollY}"
    }

    private fun saveProgress() {
        val file = activeFile ?: return
        if (screen == Screen.READER && !editorMode && loadedPages.isNotEmpty() && !programmaticPageChange) {
            val scroll = readerScroll ?: return
            val column = readerPageColumn ?: return
            updateVisiblePage(scroll.scrollY)
            val index = loadedPages.indexOfFirst { it.start == currentPageStart }
            val view = column.getChildAt(index)
            val localY = (scroll.scrollY - (view?.top ?: 0)).coerceAtLeast(0)
            val pageRange = ((view?.height ?: 0) - scroll.height).coerceAtLeast(0)
            val ratio = if (pageRange > 0) (localY.toFloat() / pageRange).coerceIn(0f, 1f) else 0f
            val viewportRatio = if (view != null && view.height > 0)
                (localY.toFloat() / view.height).coerceIn(0f, 1f) else 0f
            prefs.edit()
                .putLong(progressKey(file), currentPageStart)
                .putFloat(scrollRatioKey(file), ratio)
                .putFloat(viewportRatioKey(file), viewportRatio)
                .apply {
                    val exact = readerJumpByte
                    if (exact == null) remove(jumpKey(file)) else putLong(jumpKey(file), exact)
                }.apply()
        }
    }

    private fun showRenameDialog() {
        val file = activeFile ?: return
        ui.renameDialog(file.nameWithoutExtension) { name ->
            val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (clean.isEmpty()) return@renameDialog false
            run {
                val ext = file.extension.ifEmpty { "txt" }
                val target = uniqueFile(clean + "." + ext)
                val renamed = try { file.renameTo(target) } catch (_: Exception) { false }
                val success = renamed || (target.exists() && !file.exists())
                if (success) {
                    activeReader?.close()
                    activeReader = FilePageReader(target)
                    activeFile = target
                    currentPageStart = prefs.getLong(progressKey(target), 0L).coerceIn(0L, target.length())
                    currentPageNext = currentPageStart
                    pageStarts.clear()
                    restoreSavedPosition = actionOrigin == ActionOrigin.READER
                    showActions(actionOrigin)
                } else toast(getString(R.string.storage_error))
                success
            }
        }.show()
    }

    private fun confirmDelete() {
        val file = activeFile ?: return
        ui.components.confirm(
            title = getString(R.string.delete_confirm),
            message = file.name,
            confirmLabel = getString(R.string.delete),
            cancelLabel = getString(R.string.cancel),
            destructive = true,
        ) {
            val deleted = try { file.delete() } catch (_: Exception) { false }
            if (!deleted && file.exists()) toast(getString(R.string.storage_error)) else {
                prefs.edit().remove(progressKey(file)).remove(scrollRatioKey(file))
                    .remove(viewportRatioKey(file)).remove(jumpKey(file)).apply()
                activeFile = null
                showDirectory()
            }
        }.show()
    }

    private fun launchImporter() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        intent.type = "*/*"
        intent.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "text/markdown"))
        startActivityForResult(intent, importRequestCode)
    }

    private fun createNewDocument() {
        val file = uniqueFile("新建文本文档.txt")
        try {
            file.writeText("", Charsets.UTF_8)
            activeFile = file
            activeReader?.close()
            activeReader = FilePageReader(file)
            currentPageStart = 0L
            pageStarts.clear()
            editorMode = true
            showEditor("")
        } catch (_: Exception) {
            toast(getString(R.string.storage_error))
        }
    }

    private fun copyUriToFile(uri: Uri, target: File): Boolean {
        val temp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.part")
        return try {
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output, 32 * 1024) }
                true
            } ?: false
            if (!copied) {
                temp.delete()
                false
            } else if (temp.renameTo(target)) {
                true
            } else {
                temp.delete()
                false
            }
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    private fun copyUriToLibrary(uri: Uri) {
        executor.execute {
            val name = queryDisplayName(uri) ?: "document.txt"
            if (!name.lowercase(Locale.US).endsWith(".md") && !name.lowercase(Locale.US).endsWith(".txt")) {
                mainHandler.post {
                    toast(getString(R.string.file_type_error))
                    showSettings()
                }
                return@execute
            }
            val target = uniqueFile(name)
            val ok = copyUriToFile(uri, target)
            mainHandler.post {
                toast(if (ok) getString(R.string.import_success) else getString(R.string.storage_error))
                showDirectory()
            }
        }
    }

    private fun openExternalDocument(uri: Uri) {
        val status = ui.components.status(MiniStatus.LOADING, externalName)
        mountPage(ui.scrollPage(getString(R.string.reading), status))
        executor.execute {
            val temp = File(cacheDir, "opened_${System.currentTimeMillis()}.txt")
            val ok = copyUriToFile(uri, temp)
            mainHandler.post {
                if (!ok) {
                    toast(getString(R.string.storage_error))
                    activeExternal = false
                    showDirectory()
                } else {
                    externalTemp = temp
                    activeFile = temp
                    activeReader = FilePageReader(temp)
                    currentPageStart = 0L
                    pageStarts.clear()
                    showReader()
                }
            }
        }
    }

    private fun importExternalToLibrary() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            toast(getString(R.string.permission_needed))
            awaitingStorageSettings = true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                awaitingStorageSettings = false
                showPermissionMessage()
            }
            return
        }
        val source = externalSource ?: return
        executor.execute {
            val name = queryDisplayName(source) ?: externalName
            if (!name.lowercase(Locale.US).endsWith(".txt") && !name.lowercase(Locale.US).endsWith(".md")) {
                mainHandler.post { toast(getString(R.string.file_type_error)) }
                return@execute
            }
            val target = uniqueFile(name)
            val copied = copyUriToFile(source, target)
            if (!copied) {
                mainHandler.post { toast(getString(R.string.storage_error)) }
                return@execute
            }
            try { contentResolver.delete(source, null, null) } catch (_: Exception) { }
            mainHandler.post {
                toast(getString(R.string.import_success))
                activeExternal = false
                activeFile = null
                finish()
            }
        }
    }

    private fun navigateBack() {
        when (screen) {
            Screen.DIRECTORY -> finish()
            Screen.SETTINGS -> showDirectory()
            Screen.READER -> {
                if (editorMode) finishEditingToDirectory() else {
                    saveProgress()
                    if (activeExternal) finish() else showDirectory()
                }
            }
            Screen.ACTIONS -> when (actionOrigin) {
                ActionOrigin.DIRECTORY -> showDirectory()
                ActionOrigin.READER -> {
                    restoreSavedPosition = true
                    val jump = actionProgress?.takeIf { it.adjusted }?.let { ProgressJump(it.index, it.position) }
                    showReader(jump)
                }
                ActionOrigin.EDITOR -> showEditor(editorDraft, editorCursor)
            }
        }
    }

    private fun navigateForward() {
        when (screen) {
            Screen.DIRECTORY -> showSettings()
            Screen.READER -> showActions(if (editorMode) ActionOrigin.EDITOR else ActionOrigin.READER)
            Screen.SETTINGS, Screen.ACTIONS -> Unit
        }
    }

    private fun libraryFiles(): List<File> {
        return rootDirectory.listFiles { file ->
            file.isFile && (file.extension.equals("txt", true) || file.extension.equals("md", true))
        }?.sortedBy { it.name.lowercase(Locale.getDefault()) } ?: emptyList()
    }

    private fun documentRow(file: File): View = ui.components.row(
        title = displayTitle(file),
        subtitle = ".${file.extension.lowercase(Locale.US)}  ·  ${formatBytes(file.length())}",
        onLongClick = {
            activeExternal = false
            activeFile = file
            showActions(ActionOrigin.DIRECTORY)
            true
        },
    ) {
        activeExternal = false
        activeFile = file
        activeReader?.close()
        activeReader = FilePageReader(file)
        currentPageStart = prefs.getLong(progressKey(file), 0L).coerceIn(0L, file.length())
        restoreSavedPosition = true
        pageStarts.clear()
        showReader()
    }

    private fun markdownStyle(text: String): SpannableStringBuilder {
        val output = SpannableStringBuilder()
        var inCodeBlock = false
        val headingColor = colors.accent
        val codeBackground = ArgbEvaluator().evaluate(0.1f, colors.background, colors.outline) as Int
        val lines = text.split('\n')

        lines.forEachIndexed { index, rawLine ->
            var line = rawLine.trimEnd('\r')
            if (line.trimStart().startsWith("```")) {
                inCodeBlock = !inCodeBlock
                if (index < lines.lastIndex) output.append('\n')
                return@forEachIndexed
            }

            var headingLevel = 0
            var quote = false
            when {
                inCodeBlock -> Unit
                line.matches(Regex("\\s*(---+|\\*\\*\\*+|___+)\\s*")) -> line = ""
                line.trimStart().startsWith(">") -> {
                    quote = true
                    line = line.trimStart().removePrefix(">").removePrefix(" ")
                }
                Regex("^\\s*#{1,6}\\s+").containsMatchIn(line) -> {
                    val prefix = Regex("^\\s*#{1,6}\\s+").find(line)!!
                    headingLevel = prefix.value.count { it == '#' }
                    line = line.removeRange(prefix.range)
                }
                Regex("^\\s*[-*+]\\s+\\[[ xX]]\\s+").containsMatchIn(line) -> {
                    val prefix = Regex("^\\s*[-*+]\\s+\\[[ xX]]\\s+").find(line)!!
                    val checked = Regex("\\[[xX]]").containsMatchIn(prefix.value)
                    line = (if (checked) "✓  " else "□  ") + line.removeRange(prefix.range)
                }
                Regex("^\\s*[-*+]\\s+").containsMatchIn(line) -> {
                    val prefix = Regex("^\\s*[-*+]\\s+").find(line)!!
                    line = "•  " + line.removeRange(prefix.range)
                }
                Regex("^\\s*\\d+[.)]\\s+").containsMatchIn(line) -> {
                    val prefix = Regex("^\\s*(\\d+[.)])\\s+").find(line)!!
                    line = prefix.groupValues[1] + "  " + line.removeRange(prefix.range)
                }
                line.trimStart().startsWith("|") && line.contains("|") -> {
                    val cells = line.trim().trim('|').split('|').map { it.trim() }
                    if (cells.isNotEmpty() && cells.all { it.isEmpty() || it.matches(Regex(":?-{2,}:?")) }) {
                        line = ""
                    } else {
                        line = cells.filter { it.isNotEmpty() }.joinToString("     ·     ")
                    }
                }
            }

            val rendered = SpannableStringBuilder(line)
            if (inCodeBlock) {
                if (rendered.isNotEmpty()) {
                    rendered.setSpan(TypefaceSpan("monospace"), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(BackgroundColorSpan(codeBackground), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else {
                renderInlineMarkdown(rendered, headingColor, codeBackground)
                if (headingLevel > 0 && rendered.isNotEmpty()) {
                    rendered.setSpan(StyleSpan(Typeface.BOLD), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(RelativeSizeSpan(if (headingLevel <= 2) 1.14f else 1.07f), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(ForegroundColorSpan(headingColor), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (quote && rendered.isNotEmpty()) {
                    rendered.setSpan(ForegroundColorSpan(headingColor), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(BackgroundColorSpan(codeBackground), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            output.append(rendered)
            if (index < lines.lastIndex) output.append('\n')
        }
        return output
    }

    private fun renderInlineMarkdown(text: SpannableStringBuilder, linkColor: Int, codeBackground: Int) {
        val linkPattern = Regex("\\[([^]]+)]\\((https?://[^)]+)\\)")
        linkPattern.findAll(text.toString()).toList().asReversed().forEach { match ->
            val label = match.groups[1] ?: return@forEach
            val url = match.groups[2]?.value ?: return@forEach
            val start = label.range.first
            val end = label.range.last + 1
            text.setSpan(URLSpan(url), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(ForegroundColorSpan(linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.delete(end, match.range.last + 1)
            text.delete(match.range.first, start)
        }

        fun replaceMarkers(pattern: Regex, style: () -> Any, markerSize: Int = 1, background: Int? = null) {
            pattern.findAll(text.toString()).toList().asReversed().forEach { match ->
                val content = match.groups[1] ?: return@forEach
                val start = content.range.first
                val end = content.range.last + 1
                text.setSpan(style(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (background != null) text.setSpan(BackgroundColorSpan(background), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.delete(end, match.range.last + 1)
                text.delete(match.range.first, match.range.first + markerSize)
            }
        }

        replaceMarkers(Regex("\\*\\*(.+?)\\*\\*"), { StyleSpan(Typeface.BOLD) }, 2)
        replaceMarkers(Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)"), { StyleSpan(Typeface.ITALIC) })
        replaceMarkers(Regex("_([^_]+)_"), { StyleSpan(Typeface.ITALIC) })
        replaceMarkers(Regex("~~(.+?)~~"), { StrikethroughSpan() }, 2)
        replaceMarkers(Regex("`([^`]+)`"), { TypefaceSpan("monospace") }, 1, codeBackground)
    }

    private fun mountPage(view: View) {
        root.removeAllViews()
        view.setBackgroundColor(colors.background)
        view.animate().cancel()
        view.alpha = 0.92f
        view.translationX = 8.dp().toFloat()
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(190L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
            .start()
    }

    @Suppress("DEPRECATION")
    private fun setSystemBarsHidden(hidden: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(!hidden)
            val controller = window.decorView.windowInsetsController ?: return
            val bars = WindowInsets.Type.systemBars()
            if (hidden) {
                controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(bars)
            } else {
                controller.show(bars)
            }
        } else {
            val appearance = if (darkMode) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
            val immersive = if (hidden) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE else 0
            window.decorView.systemUiVisibility = appearance or immersive
        }
    }

    private fun applySystemTheme() {
        window.statusBarColor = colors.background
        window.navigationBarColor = colors.background
        if (Build.VERSION.SDK_INT >= 30) {
            val lightBars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.windowInsetsController?.setSystemBarsAppearance(if (darkMode) 0 else lightBars, lightBars)
        } else {
            setSystemBarsHidden(immersiveReader)
        }
    }

    private fun findScrollView(view: View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findScrollView(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun uniqueFile(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "txt")
        var candidate = File(rootDirectory, name)
        var index = 2
        while (candidate.exists()) {
            candidate = File(rootDirectory, "$base ($index).$ext")
            index++
        }
        return candidate
    }

    private fun displayTitle(file: File): String = file.nameWithoutExtension.ifEmpty { file.name }

    private fun progressKey(file: File): String = "progress:" + file.absolutePath
    private fun scrollRatioKey(file: File): String = "scroll-ratio:" + file.absolutePath
    private fun viewportRatioKey(file: File): String = "viewport-ratio:" + file.absolutePath
    private fun jumpKey(file: File): String = "jump-byte:" + file.absolutePath
    private fun savedJumpByte(file: File): Long? = prefs.getLong(jumpKey(file), -1L).takeIf { it >= 0L }

    private fun fontSizeSp(setting: Int = prefs.getInt("font_size", 4)): Float =
        13f + setting.coerceIn(0, 12) * 0.75f

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
            bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
            else -> "$bytes B"
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
    private fun Float.dp(): Int = (this * resources.displayMetrics.density).roundToInt()

    private class SwipeEditText(
        context: Context,
        private val onSwipe: (Int) -> Unit
    ) : EditText(context) {
        private var downX = 0f
        private var downY = 0f
        private var trackingSwipe = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    trackingSwipe = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!trackingSwipe && abs(dx) > 32.dp() && abs(dx) > abs(dy) * 1.2f) {
                        trackingSwipe = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    if (trackingSwipe) return true
                }
                MotionEvent.ACTION_UP -> {
                    if (trackingSwipe) {
                        val dx = event.x - downX
                        trackingSwipe = false
                        onSwipe(if (dx > 0f) 1 else -1)
                        return true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    trackingSwipe = false
                }
            }
            return super.onTouchEvent(event)
        }

        private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
    }

    private class SwipeFrameLayout(context: Context, private val callback: (Int) -> Unit) : FrameLayout(context) {
        private var downX = 0f
        private var downY = 0f
        private var tracking = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            return super.onTouchEvent(event)
        }

        private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
    }
}

