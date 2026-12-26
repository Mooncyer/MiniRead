package mini.read

import android.Manifest
import android.animation.ArgbEvaluator
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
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
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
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

private data class DirectoryEntry(
    val file: File,
    val length: Long,
    val lastModified: Long,
    val lastOpened: Long,
    val pinnedAt: Long,
)
private data class LoadedWindow(
    val currentStart: Long,
    val starts: List<Long>,
    val pages: List<Page>,
    val jumpByte: Long?,
    val jumpSourceOffset: Int?,
)
private data class ReaderAnchor(val pageStart: Long, val charactersIntoPage: Int, val exactByte: Long?, val atEnd: Boolean)
private data class EditorAnchor(val utf16Offset: Int, val atEnd: Boolean)
private data class EditorJump(val offset: Int, val atEnd: Boolean)
private data class ProgressJump(val index: Utf8CharacterIndex, val character: Long)
private data class CachedCharacterIndex(val file: File, val modified: Long, val index: Utf8CharacterIndex)
private sealed class ProgressSource {
    abstract val totalCharacters: Long
    data class Reader(val index: Utf8CharacterIndex) : ProgressSource() {
        override val totalCharacters: Long get() = index.totalCharacters
    }
    data class Editor(val index: TextCharacterIndex) : ProgressSource() {
        override val totalCharacters: Long get() = index.totalCharacters
    }
}
private class ActionProgress(val source: ProgressSource, val value: TextView, position: Long) {
    val crown = ReadingProgress.Crown()
    var position = position
    var adjusted = false
}

class MainActivity : Activity() {
    private enum class Screen { DIRECTORY, SETTINGS, READER, ACTIONS }
    private enum class ActionOrigin { DIRECTORY, READER, EDITOR }

    private lateinit var root: FrameLayout
    private lateinit var prefs: SharedPreferences
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val saveProgressRunnable = Runnable { persistProgressNow() }
    private var progressSaveScheduled = false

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
    private var refreshDirectoryOnResume = false
    private var immersiveReader = false
    private var activeDialog: Dialog? = null

    private var activityDownX = 0f
    private var activityDownY = 0f
    private var activityTrackingSwipe = false
    private var activitySwipeHandled = false
    private var activitySwipeEligible = false
    private var activityDownGeneration = 0L

    private var editorDraft = ""
    private var editorCursor = 0
    private var editorSavedScrollY = 0

    private val storageRequestCode = 41
    private val importRequestCode = 42
    private val draftMaxBytes = 4_000_000L
    private val sortModePrefKey = "doc_sort_mode"
    private val releasesUrl = "https://github.com/Mooncyer/MiniRead/releases"

    private lateinit var ui: MiniReadUi
    private val colors get() = ui.tokens.colors

    private val rootDirectory: File
        get() = File(Environment.getExternalStorageDirectory(), getString(R.string.library_directory))

    private val draftCacheFile: File
        get() = File(cacheDir, "editor_draft.tmp")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("miniread", MODE_PRIVATE)
        darkMode = prefs.getBoolean("dark_mode", true)
        ui = MiniReadUi(this, darkMode)
        root = FrameLayout(this)
        root.setBackgroundColor(colors.background)
        setContentView(root)
        applySystemTheme()

        if (savedInstanceState != null && restoreInstanceState(savedInstanceState)) {
            return
        }
        cleanupOrphanedTempFiles()
        handleIntent(intent)
        ensureStorageAndShowDirectory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        flushProgressSave()
        outState.putString("screen", screen.name)
        outState.putString("action_origin", actionOrigin.name)
        outState.putBoolean("editor_mode", editorMode)
        outState.putBoolean("active_external", activeExternal)
        outState.putString("external_source", externalSource?.toString())
        outState.putString("external_name", externalName)
        outState.putString("external_temp", externalTemp?.absolutePath)
        outState.putString("active_file", activeFile?.absolutePath)
        outState.putLong("current_page_start", currentPageStart)
        outState.putBoolean("awaiting_storage_settings", awaitingStorageSettings)
        if (editorMode) {
            val content = editor?.text?.toString() ?: editorDraft
            val cursor = editor?.selectionStart?.coerceAtLeast(0) ?: editorCursor
            val scrollY = editorScroll?.scrollY ?: editorSavedScrollY
            outState.putInt("editor_cursor", cursor)
            outState.putInt("editor_scroll_y", scrollY)
            // Keep large unsaved drafts out of the Binder transaction (1 MB limit).
            val persisted = runCatching {
                val bytes = content.toByteArray(Charsets.UTF_8)
                if (bytes.size <= draftMaxBytes) {
                    draftCacheFile.writeBytes(bytes)
                    true
                } else false
            }.getOrDefault(false)
            outState.putBoolean("has_editor_draft", persisted)
        } else {
            outState.putBoolean("has_editor_draft", false)
        }
        super.onSaveInstanceState(outState)
    }

    private fun restoreInstanceState(state: Bundle): Boolean {
        awaitingStorageSettings = state.getBoolean("awaiting_storage_settings", false)
        activeExternal = state.getBoolean("active_external", false)
        externalSource = state.getString("external_source")?.let { Uri.parse(it) }
        externalName = state.getString("external_name") ?: "document.txt"
        externalTemp = state.getString("external_temp")?.let(::File)?.takeIf { it.isFile }
        val filePath = state.getString("active_file")
        val restoredFile = filePath?.let(::File)?.takeIf { it.isFile }
        currentPageStart = state.getLong("current_page_start", 0L)
        editorMode = state.getBoolean("editor_mode", false)
        actionOrigin = state.getString("action_origin")?.let {
            runCatching { ActionOrigin.valueOf(it) }.getOrNull()
        } ?: ActionOrigin.READER
        val restoredScreen = state.getString("screen")?.let {
            runCatching { Screen.valueOf(it) }.getOrNull()
        } ?: Screen.DIRECTORY

        if (restoredFile != null) {
            activeFile = restoredFile
            activeReader = FilePageReader(restoredFile)
        } else {
            activeExternal = false
            editorMode = false
        }

        if (editorMode && restoredFile != null && state.getBoolean("has_editor_draft", false)) {
            val content = runCatching {
                if (draftCacheFile.isFile) draftCacheFile.readText(Charsets.UTF_8) else ""
            }.getOrDefault("")
            editorDraft = content
            editorCursor = state.getInt("editor_cursor", content.length).coerceIn(0, content.length)
            editorSavedScrollY = state.getInt("editor_scroll_y", 0)
        } else if (editorMode) {
            editorMode = false
        }

        when {
            awaitingStorageSettings -> showPermissionMessage()
            restoredScreen == Screen.SETTINGS -> showSettings()
            restoredScreen == Screen.ACTIONS && activeFile != null -> showActions(actionOrigin)
            restoredScreen == Screen.READER && activeFile != null -> {
                if (editorMode) showEditor(editorDraft, editorCursor, editorSavedScrollY) else showReader()
            }
            else -> ensureStorageAndShowDirectory()
        }
        return true
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleIntent(intent)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(saveProgressRunnable)
        progressSaveScheduled = false
        clearActionProgress()
        dismissActiveDialog()
        executor.shutdownNow()
        if (isFinishing) {
            deleteExternalTemp()
            deleteDraftCache()
        }
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        if (screen == Screen.DIRECTORY && !activeExternal) refreshDirectoryOnResume = true
    }

    override fun onResume() {
        super.onResume()
        if (awaitingStorageSettings) {
            awaitingStorageSettings = false
            refreshDirectoryOnResume = false
            if (hasLibraryAccess()) {
                if (!activeExternal) {
                    ensureDirectoryAsync()
                    showDirectory()
                }
            } else if (!activeExternal) {
                showPermissionMessage()
            }
        } else if (refreshDirectoryOnResume && screen == Screen.DIRECTORY &&
            !fileOperationRunning && !activeExternal && hasLibraryAccess()
        ) {
            refreshDirectoryOnResume = false
            showDirectory()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && immersiveReader) setSystemBarsHidden(true)
    }

    override fun onPause() {
        super.onPause()
        flushProgressSave()
    }

    @Suppress("DEPRECATION")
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
                activitySwipeEligible = when {
                    editorMode && screen == Screen.READER -> editor?.hasSelection() != true
                    else -> !isTouchOnInteractiveView(root, event.rawX, event.rawY)
                }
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
                if (screen == Screen.READER && !editorMode && activityDownGeneration == readerGeneration) {
                    flushProgressSave()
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
        if (view.visibility != View.VISIBLE) return false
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
                    val total = progress.source.totalCharacters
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
                ensureDirectoryAsync()
                showDirectory()
            } else {
                showPermissionMessage()
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == importRequestCode && resultCode == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                // A one-shot grant is sufficient for this copy operation.
            }
            copyUriToLibrary(uri)
        }
    }

    private fun handleIntent(incoming: Intent) {
        if (incoming.action == Intent.ACTION_VIEW && incoming.data != null) {
            val uri = incoming.data!!
            activeExternal = true
            externalSource = uri
            externalName = DocumentFiles.sanitizeFileName(queryDisplayName(uri), "document.txt")
            openExternalDocument(uri)
        }
    }

    private fun hasLibraryAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager()
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureDirectoryAsync() {
        val dir = rootDirectory
        executor.execute { runCatching { if (!dir.exists()) dir.mkdirs() } }
    }

    private fun launchAllFilesAccessSettings(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        awaitingStorageSettings = true
        return try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            )
            true
        } catch (_: Exception) {
            awaitingStorageSettings = false
            false
        }
    }

    private fun ensureStorageAndShowDirectory() {
        if (activeExternal) return
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            if (!launchAllFilesAccessSettings()) showPermissionMessage()
            return
        }
        if (Build.VERSION.SDK_INT <= 29) {
            val missing = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), storageRequestCode)
                return
            }
        }
        showDirectory()
    }

    private fun showPermissionMessage() {
        val open = ui.components.button(getString(R.string.settings)) {
            if (Build.VERSION.SDK_INT >= 30) {
                if (!launchAllFilesAccessSettings()) {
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
        flushProgressSave()
        clearActionProgress()
        characterIndex = null
        readerJumpByte = null
        screen = Screen.DIRECTORY
        actionOrigin = ActionOrigin.DIRECTORY
        val generation = ++readerGeneration
        loading = false
        activeReader = null
        activeFile = null
        readerScroll = null
        editorScroll = null
        editor = null
        immersiveReader = false
        setSystemBarsHidden(false)
        editorMode = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val page = ui.components.page()
        val inset = if (resources.configuration.isScreenRound) 0 else ui.tokens.dimensions.spaceMd.dp()
        val toolbar = LinearLayout(ui.widgetContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(inset, 0, inset, 0)
        }
        val title = TextView(ui.widgetContext).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            setTextColor(colors.onBackground)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumHeight = ui.tokens.dimensions.touchMin.dp()
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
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
        page.addView(ui.scroll(list), LinearLayout.LayoutParams(-1, 0, 1f))
        mountPage(page)

        val dir = rootDirectory
        val sortMode = currentSortMode()
        val prefsSnapshot = prefs.all
        executor.execute {
            val result = runCatching {
                if (!dir.exists()) dir.mkdirs()
                val entries = dir.listFiles { file ->
                    file.isFile && DocumentFiles.isSupportedDocumentName(file.name)
                }?.map { file ->
                    val path = file.absolutePath
                    DirectoryEntry(
                        file = file,
                        length = file.length(),
                        lastModified = file.lastModified(),
                        lastOpened = (prefsSnapshot[ReadingPrefKeys.lastOpened(path)] as? Long) ?: 0L,
                        pinnedAt = (prefsSnapshot[ReadingPrefKeys.pinnedAt(path)] as? Long) ?: 0L,
                    )
                }.orEmpty()
                DocumentSorting.sort(entries, sortMode) { entry ->
                    SortableDocument(
                        name = entry.file.name,
                        length = entry.length,
                        lastModified = entry.lastModified,
                        lastOpened = entry.lastOpened,
                        pinnedAt = entry.pinnedAt,
                    )
                }
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.DIRECTORY) {
                    return@post
                }
                val entries = result.getOrNull()
                if (entries == null) {
                    if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                        if (!launchAllFilesAccessSettings()) showPermissionMessage()
                    } else {
                        ui.addRow(list, ui.components.status(MiniStatus.ERROR, getString(R.string.storage_error)))
                    }
                    return@post
                }
                list.removeAllViews()
                if (entries.isEmpty()) {
                    ui.addRow(list, ui.components.status(
                        MiniStatus.EMPTY, getString(R.string.empty), getString(R.string.no_documents),
                    ))
                } else {
                    entries.forEach { entry -> ui.addRow(list, documentRow(entry)) }
                }
            }
        }
    }

    private fun showSettings(scrollY: Int = 0) {
        flushProgressSave()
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
        lateinit var sortButton: android.widget.Button
        sortButton = components.button(
            getString(R.string.sort_mode_value, sortModeLabel(currentSortMode())),
            MiniButtonStyle.SECONDARY,
        ) {
            val next = currentSortMode().next()
            prefs.edit().putString(sortModePrefKey, next.prefValue).apply()
            sortButton.text = getString(R.string.sort_mode_value, sortModeLabel(next))
        }
        ui.addRow(body, sortButton)
        val versionName = currentVersionName()
        if (versionName.isNotEmpty()) {
            body.addView(TextView(ui.widgetContext).apply {
                text = getString(R.string.current_version, versionName)
                textSize = ui.tokens.dimensions.captionSp.toFloat()
                setTextColor(colors.muted)
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, ui.tokens.dimensions.spaceXs.dp(), 0, ui.tokens.dimensions.spaceXs.dp())
            }, LinearLayout.LayoutParams(-1, -2))
        }
        ui.addRow(body, components.button(getString(R.string.check_updates), MiniButtonStyle.SECONDARY) {
            openReleasesPage()
        })
        val page = ui.scrollPage(getString(R.string.settings), body)
        mountPage(page)
        if (scrollY > 0) findScrollView(page)?.let { scroll -> scroll.post { scroll.scrollTo(0, scrollY) } }
    }

    private fun currentSortMode(): DocumentSortMode =
        DocumentSortMode.fromPref(prefs.getString(sortModePrefKey, null))

    private fun sortModeLabel(mode: DocumentSortMode): String = getString(
        when (mode) {
            DocumentSortMode.NAME -> R.string.sort_by_name
            DocumentSortMode.LAST_OPENED -> R.string.sort_by_recent
            DocumentSortMode.LAST_MODIFIED -> R.string.sort_by_modified
            DocumentSortMode.SIZE -> R.string.sort_by_size
        },
    )

    private fun currentVersionName(): String = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        info.versionName.orEmpty()
    }.getOrDefault("")

    private fun openReleasesPage() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(releasesUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.link_open_error))
        }
    }

    private fun setDarkMode(value: Boolean) {
        if (darkMode == value) return
        val settingsScrollY = if (screen == Screen.SETTINGS) findScrollView(root)?.scrollY ?: 0 else 0
        if (editorMode) {
            editor?.let {
                editorDraft = it.text?.toString().orEmpty()
                editorCursor = it.selectionStart.coerceAtLeast(0)
            }
            editorSavedScrollY = editorScroll?.scrollY ?: 0
            editor = null
            editorScroll = null
        }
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

    private fun showReader(jump: ProgressJump? = null, resume: Boolean = true, editorJump: EditorJump? = null) {
        clearActionProgress()
        if (editorMode) {
            val existingScroll = editorScroll
            val existingEditor = editor
            if (existingScroll != null && existingEditor != null) {
                remountEditor(existingScroll, existingEditor, editorJump)
            } else {
                showEditor(editorDraft, editorJump?.offset ?: editorCursor, editorSavedScrollY, editorJump)
            }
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
            scheduleProgressSave()
        }
        scroll.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                flushProgressSave()
            }
            false
        }
        readerScroll = scroll
        loadedPages.clear()
        scroll.addView(column, ViewGroup.LayoutParams(-1, -2))
        mountPage(scroll)
        loadInitialReaderWindow(currentPageStart, jump, resume)
    }

    private fun showActions(origin: ActionOrigin? = null) {
        clearActionProgress()
        val fromReader = screen == Screen.READER && !editorMode && origin != ActionOrigin.DIRECTORY
        val fromEditor = screen == Screen.READER && editorMode && origin != ActionOrigin.DIRECTORY
        if (fromReader) flushProgressSave()
        val anchor = if (fromReader) captureReaderAnchor() else null
        var editorAnchor: EditorAnchor? = null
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
            editorSavedScrollY = editorScroll?.scrollY ?: editorSavedScrollY
            if (fromEditor) editorAnchor = captureEditorAnchor()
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
        if (!activeExternal && file != null && (actionOrigin == ActionOrigin.READER || actionOrigin == ActionOrigin.EDITOR)) {
            body.addView(progressSlot)
        }
        if (activeExternal) {
            ui.addRow(body, components.button(getString(R.string.import_to_notes)) { importExternalToLibrary() })
        } else if (editorMode) {
            ui.addRow(body, components.button(getString(R.string.exit_edit)) { finishEditing() })
            ui.addRow(body, components.button(getString(R.string.insert_newline), MiniButtonStyle.SECONDARY) { insertNewline() })
        } else {
            if (file != null) {
                val pinLabel = getString(if (isPinned(file)) R.string.unpin else R.string.pin_to_top)
                ui.addRow(body, components.button(pinLabel, MiniButtonStyle.SECONDARY) { togglePin(file) })
            }
            ui.addRow(body, components.button(getString(R.string.rename), MiniButtonStyle.SECONDARY) { showRenameDialog() })
            ui.addRow(body, components.button(getString(R.string.edit)) { beginEditing() })
            ui.addRow(body, components.button(getString(R.string.delete), MiniButtonStyle.DANGER) { confirmDelete() })
        }
        mountPage(ui.scrollPage(activeFile?.let { displayTitle(it) } ?: externalName, body))
        if (file != null && progressSlot.parent === body) {
            if (actionOrigin == ActionOrigin.EDITOR) {
                prepareEditorActionProgress(editorDraft, editorAnchor, progressSlot)
            } else {
                prepareActionProgress(file, anchor, progressSlot)
            }
        }
    }

    private fun isPinned(file: File): Boolean =
        prefs.getLong(ReadingPrefKeys.pinnedAt(file.absolutePath), 0L) > 0L

    private fun togglePin(file: File) {
        val key = ReadingPrefKeys.pinnedAt(file.absolutePath)
        if (isPinned(file)) {
            prefs.edit().remove(key).apply()
            toast(getString(R.string.unpinned))
        } else {
            val maxExisting = prefs.all.entries
                .filter { it.key.startsWith(ReadingPrefKeys.PINNED_AT_PREFIX) }
                .mapNotNull { it.value as? Long }
                .maxOrNull() ?: 0L
            val nextPinnedAt = maxOf(System.currentTimeMillis(), maxExisting + 1L)
            prefs.edit().putLong(key, nextPinnedAt).apply()
            toast(getString(R.string.pinned_to_top))
        }
        if (actionOrigin == ActionOrigin.DIRECTORY) showDirectory() else showActions(actionOrigin)
    }

    private fun captureEditorAnchor(): EditorAnchor {
        val fallback = EditorAnchor(editorCursor.coerceIn(0, editorDraft.length), false)
        val field = editor ?: return fallback
        val scroll = editorScroll ?: return fallback
        val layout = field.layout ?: return fallback
        val atEnd = scroll.scrollY > 0 && !scroll.canScrollVertically(1)
        val y = (scroll.scrollY - field.top - field.totalPaddingTop).coerceAtLeast(0)
        val line = layout.getLineForVertical(y)
        return EditorAnchor(layout.getLineStart(line).coerceIn(0, editorDraft.length), atEnd)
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
        val index = loadedPages.indices.firstOrNull { i ->
            val child = column.getChildAt(i)
            child != null && child.bottom > scroll.scrollY
        } ?: loadedPages.lastIndex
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
        val generation = readerGeneration
        val snapshot = anchor ?: ReaderAnchor(currentPageStart, 0, savedJumpByte(file), false)
        val cached = characterIndex
        progressTask = executor.submit {
            val result = runCatching {
                val length = file.length()
                if (length <= ReadingProgress.MIN_CHARACTERS) return@runCatching null
                val modified = file.lastModified()
                val reusable = cached?.takeIf { it.file == file && it.modified == modified && it.index.byteLength == length }
                val index = reusable?.index ?: Utf8CharacterIndex.build(file)
                val position = when {
                    index.totalCharacters <= ReadingProgress.MIN_CHARACTERS -> 0L
                    snapshot.exactByte != null -> index.characterAtByte(snapshot.exactByte)
                    snapshot.atEnd -> index.totalCharacters
                    else -> index.characterAtByte(snapshot.pageStart) + snapshot.charactersIntoPage
                }
                Triple(index, position.coerceIn(0L, index.totalCharacters), modified)
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.ACTIONS ||
                    actionOrigin != ActionOrigin.READER || activeFile != file || !slot.isAttachedToWindow
                ) return@post
                progressTask = null
                val payload = result.getOrNull() ?: return@post
                val (index, position, modified) = payload
                characterIndex = CachedCharacterIndex(file, modified, index)
                if (index.totalCharacters <= ReadingProgress.MIN_CHARACTERS) return@post
                mountActionProgress(ProgressSource.Reader(index), position, slot)
            }
        }
    }

    private fun prepareEditorActionProgress(draft: String, anchor: EditorAnchor?, slot: FrameLayout) {
        val generation = readerGeneration
        val snapshot = anchor ?: EditorAnchor(editorCursor.coerceIn(0, draft.length), false)
        progressTask = executor.submit {
            val result = runCatching {
                if (draft.length <= ReadingProgress.MIN_CHARACTERS) return@runCatching null
                val index = TextCharacterIndex.build(draft)
                if (index.totalCharacters <= ReadingProgress.MIN_CHARACTERS) return@runCatching null
                val position = if (snapshot.atEnd) {
                    index.totalCharacters
                } else {
                    index.characterAtOffset(snapshot.utf16Offset)
                }
                index to position.coerceIn(0L, index.totalCharacters)
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.ACTIONS ||
                    actionOrigin != ActionOrigin.EDITOR || !editorMode || !slot.isAttachedToWindow
                ) return@post
                progressTask = null
                val payload = result.getOrNull() ?: return@post
                val (index, position) = payload
                mountActionProgress(ProgressSource.Editor(index), position, slot)
            }
        }
    }

    private fun mountActionProgress(source: ProgressSource, position: Long, slot: FrameLayout) {
        val body = ui.column().apply {
            val d = ui.tokens.dimensions
            val inset = if (resources.configuration.isScreenRound) 0 else d.spaceMd.dp()
            setPaddingRelative(inset, d.spaceXs.dp(), inset, d.spaceSm.dp())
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
        val progress = ActionProgress(source, value, position)
        actionProgress = progress
        renderActionProgress(progress)
        slot.visibility = View.VISIBLE
    }

    private fun renderActionProgress(progress: ActionProgress) {
        val total = progress.source.totalCharacters
        progress.value.text = getString(
            R.string.reading_progress_value,
            ReadingProgress.percent(progress.position, total),
            progress.position,
            total,
        )
    }

    private fun beginEditing() {
        val file = activeFile ?: return
        if (fileOperationRunning) return
        fileOperationRunning = true
        val generation = readerGeneration
        executor.execute {
            val length = file.length()
            if (length > draftMaxBytes) {
                mainHandler.post {
                    fileOperationRunning = false
                    if (isDestroyed || isFinishing || generation != readerGeneration || activeFile != file) return@post
                    toast(getString(R.string.edit_too_large))
                }
                return@execute
            }
            val result = runCatching {
                FileInputStream(file).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            mainHandler.post {
                fileOperationRunning = false
                if (isDestroyed || isFinishing || generation != readerGeneration || activeFile != file) return@post
                val content = result.getOrNull()
                if (content == null) {
                    toast(getString(R.string.read_error))
                    return@post
                }
                editorMode = true
                editor = null
                editorScroll = null
                editorSavedScrollY = 0
                showEditor(content)
            }
        }
    }

    private fun remountEditor(scroll: ScrollView, field: EditText, jump: EditorJump? = null) {
        clearActionProgress()
        screen = Screen.READER
        val generation = ++readerGeneration
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        setSystemBarsHidden(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        (scroll.parent as? ViewGroup)?.removeView(scroll)
        mountPage(scroll)
        if (jump != null) {
            applyEditorJump(scroll, field, jump, generation)
        } else {
            field.requestFocus()
            field.setSelection(editorCursor.coerceIn(0, field.length()))
            scroll.post {
                if (editorScroll === scroll) scroll.scrollTo(0, editorSavedScrollY)
            }
        }
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun showEditor(
        content: String,
        cursorPosition: Int = content.length,
        scrollY: Int = 0,
        jump: EditorJump? = null,
    ) {
        clearActionProgress()
        screen = Screen.READER
        val generation = ++readerGeneration
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        setSystemBarsHidden(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        editorDraft = content
        editorCursor = cursorPosition.coerceIn(0, content.length)
        editorSavedScrollY = scrollY
        val field = EditText(ui.widgetContext).apply {
            setText(content)
            setTextColor(colors.onBackground)
            setHintTextColor(colors.muted)
            setTextSize(fontSizeSp())
            setLineSpacing(2f, 1.15f)
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            showSoftInputOnFocus = true
            setPadding(8.dp(), 6.dp(), 8.dp(), 8.dp())
            background = null
            minHeight = resources.displayMetrics.heightPixels
        }
        editor = field
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                // Avoid copying the entire document (up to 4 MB) on every keystroke.
                editorCursor = field.selectionStart.coerceAtLeast(0)
            }
        })
        val scroll = ScrollView(ui.widgetContext)
        scroll.isFillViewport = true
        scroll.setBackgroundColor(colors.background)
        scroll.addView(field, ViewGroup.LayoutParams(-1, -2))
        editorScroll = scroll
        mountPage(scroll)
        if (jump != null) {
            applyEditorJump(scroll, field, jump, generation)
        } else {
            field.requestFocus()
            field.setSelection(editorCursor.coerceIn(0, field.length()))
            if (scrollY > 0) scroll.post { if (editorScroll === scroll) scroll.scrollTo(0, scrollY) }
        }
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun applyEditorJump(scroll: ScrollView, field: EditText, jump: EditorJump, generation: Long) {
        val targetOffset = field.text.codePointBoundary(jump.offset.coerceIn(0, field.length()))
        editorCursor = targetOffset
        field.requestFocus()
        field.setSelection(targetOffset)
        scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                if (isDestroyed || generation != readerGeneration || editorScroll !== scroll) return true
                val layout = field.layout
                val targetY = when {
                    jump.atEnd -> (field.height - scroll.height).coerceAtLeast(0)
                    targetOffset == 0 -> 0
                    layout != null -> {
                        val line = layout.getLineForOffset(targetOffset.coerceIn(0, field.length()))
                        (field.top + field.totalPaddingTop + layout.getLineTop(line)).coerceAtLeast(0)
                    }
                    else -> editorSavedScrollY
                }
                scroll.scrollTo(0, targetY)
                editorSavedScrollY = targetY
                return true
            }
        })
    }

    private fun finishEditing() = saveEditor(returnToDirectory = false)

    private fun finishEditingToDirectory() = saveEditor(returnToDirectory = true)

    private fun saveEditor(returnToDirectory: Boolean) {
        val file = activeFile ?: return
        if (fileOperationRunning) return
        val value = editor?.text?.toString() ?: editorDraft
        fileOperationRunning = true
        executor.execute {
            val atomic = android.util.AtomicFile(file)
            var output: FileOutputStream? = null
            val success = try {
                val bytes = value.toByteArray(Charsets.UTF_8)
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
                if (isDestroyed || isFinishing) return@post
                if (!success) {
                    toast(getString(R.string.storage_error))
                    return@post
                }
                deleteDraftCache()
                editorMode = false
                editor = null
                editorScroll = null
                editorDraft = ""
                editorCursor = 0
                editorSavedScrollY = 0
                characterIndex = null
                clearProgressPrefs(file)
                recordLastOpened(file)
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
                if (returnToDirectory) {
                    activeFile = null
                    showDirectory()
                } else {
                    activeReader = FilePageReader(file)
                    currentPageStart = 0L
                    currentPageNext = 0L
                    pageStarts.clear()
                    showReader(resume = false)
                }
            }
        }
    }

    private fun insertNewline() {
        val target = editor
        val scroll = editorScroll
        if (target != null && scroll != null) {
            val start = editorCursor.coerceIn(0, target.length())
            target.text?.insert(start, "\n")
            editorCursor = (start + 1).coerceAtMost(target.length())
            remountEditor(scroll, target)
            return
        }
        val start = editorCursor.coerceIn(0, editorDraft.length)
        editorDraft = editorDraft.substring(0, start) + "\n" + editorDraft.substring(start)
        editorCursor = (start + 1).coerceAtMost(editorDraft.length)
        showEditor(editorDraft, editorCursor, editorSavedScrollY)
    }

    private fun loadInitialReaderWindow(offset: Long, jump: ProgressJump?, resume: Boolean) {
        val file = activeFile ?: return
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        loading = true
        val generation = readerGeneration
        val isMd = file.extension.equals("md", true)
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
                if (starts.size > 1) {
                    val prevStart = starts[starts.lastIndex - 1]
                    val prevFence = if (isMd) reader.markdownFenceBefore(prevStart) else null
                    pages += reader.readPageWithFence(prevStart, prevFence)
                }
                var cursor = currentStart
                var fence = if (pages.isNotEmpty() && isMd) {
                    pages.last().endFence
                } else if (isMd) {
                    reader.markdownFenceBefore(currentStart)
                } else null
                var count = 0
                while (count < 3 && cursor < length) {
                    val page = reader.readPageWithFence(cursor, fence)
                    pages += page
                    fence = page.endFence
                    count++
                    if (page.nextStart >= length) break
                    cursor = page.nextStart
                    starts += cursor
                }
                val sourceOffset = jumpByte?.takeIf { it < length }?.let { reader.sourceOffset(currentStart, it) }
                LoadedWindow(currentStart, starts.distinct().sorted(), pages, jumpByte, sourceOffset)
            }
            mainHandler.post main@{
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.READER ||
                    editorMode || activeReader !== reader || readerPageColumn !== column
                ) return@main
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
                scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        if (isDestroyed || generation != readerGeneration || readerScroll !== scroll) return true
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
                                val displayed = if (isMd) matchingLineOffset(page.text, view.text, source) else source
                                val line = view.layout.getLineForOffset(view.text.codePointBoundary(displayed))
                                view.top + view.totalPaddingTop + view.layout.getLineTop(line)
                            }
                            else -> (view?.top ?: 0) + if (viewportRatio >= 0f) {
                                (pageHeight * viewportRatio.coerceIn(0f, 1f)).roundToInt()
                            } else (legacyRange * legacyRatio).roundToInt()
                        }
                        scroll.scrollTo(0, targetY.coerceAtLeast(0))
                        readerJumpByte = window.jumpByte
                        currentPageStart = window.currentStart
                        currentPageNext = loadedPages.getOrNull(index)?.nextStart ?: reader.length()
                        loading = false
                        programmaticPageChange = false
                        updateVisiblePage(scroll.scrollY)
                        flushProgressSave()
                        return true
                    }
                })
            }
        }
    }

    private fun createReaderPageView(file: File, page: Page): TextView {
        val codeBackground = ArgbEvaluator().evaluate(0.1f, colors.background, colors.outline) as Int
        return TextView(ui.widgetContext).apply {
            setTextColor(colors.onBackground)
            setTextSize(fontSizeSp())
            setLineSpacing(2f, 1.18f)
            setPadding(8.dp(), 6.dp(), 8.dp(), 8.dp())
            setTextIsSelectable(true)
            setTypeface(Typeface.create("sans", Typeface.NORMAL))
            setLinkTextColor(colors.accent)
            movementMethod = LinkMovementMethod.getInstance()
            text = if (file.extension.equals("md", true)) {
                MarkdownRenderer.render(ui.widgetContext, page.text, page.startFence, colors.accent, codeBackground)
            } else {
                page.text
            }
        }
    }

    private fun loadNextPageIfNeeded() {
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        val file = activeFile ?: return
        val last = loadedPages.lastOrNull() ?: return
        if (last.nextStart >= reader.length() || loading || programmaticPageChange) return
        loading = true
        val generation = readerGeneration
        val isMd = file.extension.equals("md", true)
        executor.execute {
            val result = runCatching {
                if (isMd) reader.readPageWithFence(last.nextStart, last.endFence)
                else reader.readPage(last.nextStart)
            }
            mainHandler.post next@{
                if (isDestroyed || isFinishing || generation != readerGeneration ||
                    screen != Screen.READER || readerPageColumn !== column
                ) return@next
                val page = result.getOrNull()
                if (page == null || page.text.isEmpty()) {
                    loading = false
                    return@next
                }
                programmaticPageChange = true
                loadedPages += page
                if (!pageStarts.contains(page.start)) pageStarts += page.start
                column.addView(createReaderPageView(file, page))
                scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        if (isDestroyed || generation != readerGeneration || readerScroll !== scroll) return true
                        programmaticPageChange = false
                        loading = false
                        updateVisiblePage(scroll.scrollY)
                        return true
                    }
                })
            }
        }
    }

    private fun loadPreviousPageIfNeeded() {
        val reader = activeReader ?: return
        val column = readerPageColumn ?: return
        val scroll = readerScroll ?: return
        val file = activeFile ?: return
        val first = loadedPages.firstOrNull() ?: return
        val index = pageStarts.indexOf(first.start)
        if (index <= 0 || loading || programmaticPageChange) return
        val previousStart = pageStarts[index - 1]
        val generation = readerGeneration
        val isMd = file.extension.equals("md", true)
        loading = true
        executor.execute {
            val result = runCatching {
                if (isMd) {
                    reader.readPageWithFence(previousStart, reader.markdownFenceBefore(previousStart))
                } else {
                    reader.readPage(previousStart)
                }
            }
            mainHandler.post next@{
                if (isDestroyed || isFinishing || generation != readerGeneration ||
                    screen != Screen.READER || readerPageColumn !== column
                ) return@next
                val page = result.getOrNull()
                if (page == null || page.text.isEmpty()) {
                    loading = false
                    return@next
                }
                val oldHeight = column.height
                programmaticPageChange = true
                loadedPages.add(0, page)
                column.addView(createReaderPageView(file, page), 0)
                scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        if (isDestroyed || generation != readerGeneration || readerScroll !== scroll) return true
                        val delta = (column.height - oldHeight).coerceAtLeast(0)
                        if (delta > 0) scroll.scrollBy(0, delta)
                        programmaticPageChange = false
                        loading = false
                        updateVisiblePage(scroll.scrollY)
                        return true
                    }
                })
            }
        }
    }

    private fun updateVisiblePage(scrollY: Int) {
        val column = readerPageColumn ?: return
        val index = loadedPages.indices.firstOrNull { i ->
            val child = column.getChildAt(i)
            child != null && child.bottom > scrollY + 4.dp()
        } ?: (loadedPages.size - 1).coerceAtLeast(0)
        val page = loadedPages.getOrNull(index) ?: return
        currentPageStart = page.start
        currentPageNext = page.nextStart
        // Keep diagnostic window state out of contentDescription so TalkBack reads document text.
        readerScroll?.tag = "readerWindow first=${loadedPages.firstOrNull()?.start ?: 0} current=${page.start} last=${loadedPages.lastOrNull()?.start ?: 0} scroll=${readerScroll?.scrollY ?: scrollY}"
    }

    private fun scheduleProgressSave() {
        if (progressSaveScheduled) return
        progressSaveScheduled = true
        mainHandler.postDelayed(saveProgressRunnable, 350L)
    }

    private fun flushProgressSave() {
        if (progressSaveScheduled) {
            mainHandler.removeCallbacks(saveProgressRunnable)
            progressSaveScheduled = false
        }
        persistProgressNow()
    }

    private fun persistProgressNow() {
        progressSaveScheduled = false
        val file = activeFile ?: return
        if (screen == Screen.READER && !editorMode && loadedPages.isNotEmpty() && !programmaticPageChange) {
            val scroll = readerScroll ?: return
            val column = readerPageColumn ?: return
            updateVisiblePage(scroll.scrollY)
            val index = loadedPages.indexOfFirst { it.start == currentPageStart }
            val view = if (index >= 0) column.getChildAt(index) else null
            val localY = (scroll.scrollY - (view?.top ?: 0)).coerceAtLeast(0)
            val pageRange = ((view?.height ?: 0) - scroll.height).coerceAtLeast(0)
            val ratio = if (pageRange > 0) (localY.toFloat() / pageRange).coerceIn(0f, 1f) else 0f
            val viewportRatio = if (view != null && view.height > 0) {
                (localY.toFloat() / view.height).coerceIn(0f, 1f)
            } else 0f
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

    private fun clearProgressPrefs(file: File) {
        prefs.edit().apply {
            ReadingPrefKeys.allFor(file.absolutePath).forEach(::remove)
        }.apply()
    }

    private fun clearDocumentPrefs(file: File) {
        prefs.edit().apply {
            ReadingPrefKeys.allDocumentKeysFor(file.absolutePath).forEach(::remove)
        }.apply()
    }

    private fun recordLastOpened(file: File) {
        prefs.edit().putLong(ReadingPrefKeys.lastOpened(file.absolutePath), System.currentTimeMillis()).apply()
    }

    private fun migrateProgressPrefs(oldFile: File, newFile: File) {
        val all = prefs.all
        val editor = prefs.edit()
        ReadingPrefKeys.migrate(
            oldPath = oldFile.absolutePath,
            newPath = newFile.absolutePath,
            readValue = { key -> all[key] },
            writeValue = { key, value ->
                when (value) {
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Int -> editor.putInt(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                }
            },
            removeKey = { key -> editor.remove(key) },
        )
        editor.apply()
    }

    private fun showRenameDialog() {
        val file = activeFile ?: return
        val ext = file.extension.ifEmpty { "txt" }
        val dialog = ui.renameDialog(file.nameWithoutExtension) { name, done ->
            val clean = DocumentFiles.sanitizeDocumentBaseName(name, ext)
            if (clean.isEmpty()) {
                done(false)
                return@renameDialog
            }
            val desiredName = "$clean.$ext"
            if (desiredName == file.name) {
                done(true)
                return@renameDialog
            }
            if (fileOperationRunning) {
                done(false)
                return@renameDialog
            }
            fileOperationRunning = true
            val generation = readerGeneration
            executor.execute {
                val outcome = runCatching {
                    val target = DocumentFiles.uniqueFile(rootDirectory, desiredName)
                    val renamed = file.renameTo(target)
                    val success = renamed || (target.exists() && !file.exists())
                    if (success) target else null
                }
                mainHandler.post {
                    fileOperationRunning = false
                    if (isDestroyed || isFinishing) return@post
                    val target = outcome.getOrNull()
                    if (target != null && generation == readerGeneration) {
                        migrateProgressPrefs(file, target)
                        characterIndex = null
                        activeReader = FilePageReader(target)
                        activeFile = target
                        currentPageStart = prefs.getLong(progressKey(target), 0L).coerceIn(0L, target.length())
                        currentPageNext = currentPageStart
                        pageStarts.clear()
                        done(true)
                        showActions(actionOrigin)
                    } else if (target != null) {
                        migrateProgressPrefs(file, target)
                        done(true)
                    } else {
                        toast(getString(R.string.storage_error))
                        done(false)
                    }
                }
            }
        }
        showTrackedDialog(dialog)
    }

    private fun confirmDelete() {
        val file = activeFile ?: return
        val dialog = ui.components.confirm(
            title = getString(R.string.delete_confirm),
            message = file.name,
            confirmLabel = getString(R.string.delete),
            cancelLabel = getString(R.string.cancel),
            destructive = true,
        ) {
            if (fileOperationRunning) return@confirm
            fileOperationRunning = true
            executor.execute {
                val deleted = runCatching { file.delete() }.getOrDefault(false)
                val stillExists = file.exists()
                mainHandler.post {
                    fileOperationRunning = false
                    if (isDestroyed || isFinishing) return@post
                    if (!deleted && stillExists) {
                        toast(getString(R.string.storage_error))
                    } else {
                        clearDocumentPrefs(file)
                        characterIndex = null
                        activeReader = null
                        activeFile = null
                        showDirectory()
                    }
                }
            }
        }
        showTrackedDialog(dialog)
    }

    private fun showTrackedDialog(dialog: Dialog) {
        dismissActiveDialog()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        dialog.show()
    }

    private fun dismissActiveDialog() {
        activeDialog?.let { if (it.isShowing) it.dismiss() }
        activeDialog = null
    }

    @Suppress("DEPRECATION")
    private fun launchImporter() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "text/markdown"))
        }
        startActivityForResult(intent, importRequestCode)
    }

    private fun createNewDocument() {
        if (fileOperationRunning) return
        fileOperationRunning = true
        val defaultName = getString(R.string.new_document_default_name) + ".txt"
        executor.execute {
            val result = runCatching {
                val file = DocumentFiles.createUniqueFile(rootDirectory, defaultName)
                file
            }
            mainHandler.post {
                fileOperationRunning = false
                if (isDestroyed || isFinishing) return@post
                val file = result.getOrNull()
                if (file == null) {
                    toast(getString(R.string.storage_error))
                    return@post
                }
                activeExternal = false
                activeFile = file
                activeReader = FilePageReader(file)
                recordLastOpened(file)
                currentPageStart = 0L
                pageStarts.clear()
                characterIndex = null
                editorMode = true
                editor = null
                editorScroll = null
                editorSavedScrollY = 0
                showEditor("")
            }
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
            val name = DocumentFiles.sanitizeFileName(queryDisplayName(uri), "document.txt")
            if (!DocumentFiles.isSupportedDocumentName(name)) {
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    toast(getString(R.string.file_type_error))
                    showSettings()
                }
                return@execute
            }
            val ok = runCatching {
                val target = DocumentFiles.createUniqueFile(rootDirectory, name)
                val copied = copyUriToFile(uri, target)
                if (!copied) target.delete()
                copied
            }.getOrDefault(false)
            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                toast(if (ok) getString(R.string.import_success) else getString(R.string.storage_error))
                showDirectory()
            }
        }
    }

    private fun openExternalDocument(uri: Uri) {
        clearActionProgress()
        editorMode = false
        editor = null
        editorScroll = null
        editorDraft = ""
        editorCursor = 0
        editorSavedScrollY = 0
        val generation = ++readerGeneration
        val extension = DocumentFiles.resolveExternalTempExtension(externalName)
        val status = ui.components.status(MiniStatus.LOADING, externalName)
        mountPage(ui.scrollPage(getString(R.string.reading), status))
        executor.execute {
            val temp = File(cacheDir, "opened_${System.currentTimeMillis()}.$extension")
            val ok = copyUriToFile(uri, temp)
            if (!ok) temp.delete()
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration) {
                    temp.delete()
                    return@post
                }
                if (!ok) {
                    toast(getString(R.string.storage_error))
                    activeExternal = false
                    externalSource = null
                    ensureStorageAndShowDirectory()
                } else {
                    deleteExternalTemp()
                    externalTemp = temp
                    activeFile = temp
                    activeReader = FilePageReader(temp)
                    currentPageStart = 0L
                    pageStarts.clear()
                    characterIndex = null
                    showReader()
                }
            }
        }
    }

    private fun deleteExternalTemp() {
        val temp = externalTemp
        externalTemp = null
        if (temp != null) runCatching { temp.delete() }
    }

    private fun deleteDraftCache() {
        runCatching { if (draftCacheFile.exists()) draftCacheFile.delete() }
    }

    private fun cleanupOrphanedTempFiles() {
        val dir = cacheDir
        executor.execute {
            runCatching {
                dir.listFiles { file -> file.isFile && file.name.startsWith("opened_") }
                    ?.forEach { it.delete() }
            }
        }
    }

    private fun importExternalToLibrary() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            toast(getString(R.string.permission_needed))
            if (!launchAllFilesAccessSettings()) showPermissionMessage()
            return
        }
        val source = externalSource ?: return
        executor.execute {
            val name = DocumentFiles.sanitizeFileName(queryDisplayName(source) ?: externalName, "document.txt")
            if (!DocumentFiles.isSupportedDocumentName(name)) {
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    toast(getString(R.string.file_type_error))
                }
                return@execute
            }
            val copied = runCatching {
                val target = DocumentFiles.createUniqueFile(rootDirectory, name)
                val ok = copyUriToFile(source, target)
                if (!ok) target.delete()
                ok
            }.getOrDefault(false)
            if (!copied) {
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    toast(getString(R.string.storage_error))
                }
                return@execute
            }
            // Intended move semantics: remove source URI when supported by the provider.
            try { contentResolver.delete(source, null, null) } catch (_: Exception) { }
            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                toast(getString(R.string.import_success))
                deleteExternalTemp()
                activeExternal = false
                externalSource = null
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
                    flushProgressSave()
                    if (activeExternal) finish() else showDirectory()
                }
            }
            Screen.ACTIONS -> when (actionOrigin) {
                ActionOrigin.DIRECTORY -> showDirectory()
                ActionOrigin.READER -> {
                    val jump = actionProgress?.takeIf { it.adjusted }?.let {
                        val source = it.source as? ProgressSource.Reader ?: return@let null
                        ProgressJump(source.index, it.position)
                    }
                    showReader(jump)
                }
                ActionOrigin.EDITOR -> {
                    val editorJump = actionProgress?.takeIf { it.adjusted }?.let {
                        val source = it.source as? ProgressSource.Editor ?: return@let null
                        EditorJump(source.index.offsetAtCharacter(it.position), it.position >= source.totalCharacters)
                    }
                    showReader(editorJump = editorJump)
                }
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

    private fun documentRow(entry: DirectoryEntry): View {
        val file = entry.file
        val details = ".${file.extension.lowercase(Locale.US)}  ·  ${formatBytes(entry.length)}"
        val subtitle = if (entry.pinnedAt > 0L) "${getString(R.string.pinned_badge)}  ·  $details" else details
        return ui.components.row(
            title = displayTitle(file),
            subtitle = subtitle,
            onLongClick = {
                activeExternal = false
                activeFile = file
                showActions(ActionOrigin.DIRECTORY)
                true
            },
        ) {
            activeExternal = false
            activeFile = file
            activeReader = FilePageReader(file)
            recordLastOpened(file)
            currentPageStart = prefs.getLong(progressKey(file), 0L).coerceIn(0L, entry.length)
            pageStarts.clear()
            showReader()
        }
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
            val immersive = if (hidden) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else 0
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
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findScrollView(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun displayTitle(file: File): String = file.nameWithoutExtension.ifEmpty { file.name }

    private fun progressKey(file: File): String = ReadingPrefKeys.progress(file.absolutePath)
    private fun scrollRatioKey(file: File): String = ReadingPrefKeys.scrollRatio(file.absolutePath)
    private fun viewportRatioKey(file: File): String = ReadingPrefKeys.viewportRatio(file.absolutePath)
    private fun jumpKey(file: File): String = ReadingPrefKeys.jumpByte(file.absolutePath)
    private fun savedJumpByte(file: File): Long? = prefs.getLong(jumpKey(file), -1L).takeIf { it >= 0L }

    private fun fontSizeSp(setting: Int = prefs.getInt("font_size", 4)): Float =
        13f + setting.coerceIn(0, 12) * 0.75f

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
        bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024f)
        else -> "$bytes B"
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
    private fun Float.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
}
