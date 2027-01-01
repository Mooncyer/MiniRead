package mini.read

import android.Manifest
import android.animation.ArgbEvaluator
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import mini.ui.CrownDispatcher
import mini.ui.CrownMode
import mini.ui.MiniAction
import mini.ui.MiniBackDispatcher
import mini.ui.MiniButtonStyle
import mini.ui.MiniConfirmStyle
import mini.ui.MiniDialogHost
import mini.ui.MiniHomeExit
import mini.ui.MiniScrollState
import mini.ui.MiniSwipeBackCallbacks
import mini.ui.MiniSwipeBackLayout
import mini.ui.MiniThemeHelper
import mini.ui.MiniThemeMode
import mini.ui.MiniWindowBars
import mini.ui.MiniSeekRow
import mini.ui.MiniStatus
import mini.ui.MiniTransitions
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
    val isFolder: Boolean = false,
    val folderItemCount: Int = 0,
)
private data class DirectorySnapshotItem(
    val path: String,
    val name: String,
    val length: Long,
    val lastModified: Long,
    val lastOpened: Long,
    val pinnedAt: Long,
    val isFolder: Boolean,
    val folderItemCount: Int,
)
private class CachedDirectoryPage(
    val path: String,
    val darkMode: Boolean,
    var sortMode: DocumentSortMode,
    val page: View,
    val scroll: ScrollView,
    val list: LinearLayout,
    var snapshot: List<DirectorySnapshotItem>,
)
private class CachedEpubChapterRow(
    val chapter: EpubChapter,
    val rowView: View,
)
private class CachedEpubChaptersPage(
    var bookFile: File,
    val darkMode: Boolean,
    val chapterCount: Int,
    val page: View,
    val scroll: ScrollView,
    val body: LinearLayout,
    var continueButton: Button?,
    val continueInsertIndex: Int,
    val chapterRows: List<CachedEpubChapterRow>,
)
private class CachedEpubReaderPage(
    var bookFile: File,
    var bookModified: Long,
    val chapterHref: String,
    val darkMode: Boolean,
    val fontSizeSetting: Int,
    val page: View,
    val scroll: ScrollView,
    val column: LinearLayout,
    val content: EpubChapterContent,
)
private class CachedSettingsPage(
    val page: View,
    val scroll: ScrollView,
    val darkMode: Boolean,
    val languageTag: String,
    val libraryPublic: Boolean,
    val crownCustomEnabled: Boolean,
    val crownMode: CrownMode,
    val crownSensitivity: Int,
    val fontSizeSetting: Int,
)
private class CachedTextReaderPage(
    var file: File,
    var fileModified: Long,
    var fileLength: Long,
    val darkMode: Boolean,
    val fontSizeSetting: Int,
    val page: View,
    val scroll: ScrollView,
    val column: LinearLayout,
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
    data class EpubChapter(override val totalCharacters: Long) : ProgressSource()
}
private class ActionProgress(val source: ProgressSource, val value: TextView, position: Long) {
    val crown = ReadingProgress.Crown()
    var position = position
    var adjusted = false
}

class MainActivity : Activity() {
    private enum class Screen {
        DIRECTORY,
        SETTINGS,
        SETTINGS_APPEARANCE,
        SETTINGS_CROWN,
        SETTINGS_LANGUAGE,
        SETTINGS_LIBRARY,
        ABOUT,
        EPUB_CHAPTERS,
        READER,
        ACTIONS,
    }
    private enum class ActionOrigin { DIRECTORY, EPUB_CHAPTERS, READER, EDITOR }
    private enum class NavTransition { PUSH, POP, FADE, NONE, SWAP }

    private lateinit var root: MiniSwipeBackLayout
    private lateinit var prefs: SharedPreferences
    private val readExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val saveProgressRunnable = Runnable { persistProgressNow() }
    private var progressSaveScheduled = false
    private lateinit var crown: CrownDispatcher
    private val dialogHost = MiniDialogHost { syncCrownTarget() }
    private val backDispatcher by lazy {
        MiniBackDispatcher(
            activity = this,
            onBackInvoked = { if (!fileOperationRunning) navigateBack() },
        )
    }

    private var screen = Screen.DIRECTORY
    private var actionOrigin = ActionOrigin.READER
    private var activePageView: View? = null
    private var activeScrollView: ScrollView? = null
    private val directoryCaches = mutableMapOf<String, CachedDirectoryPage>()
    private var cachedEpubChapters: CachedEpubChaptersPage? = null
    private var cachedEpubReader: CachedEpubReaderPage? = null
    private var cachedTextReader: CachedTextReaderPage? = null
    private var cachedSettingsPage: CachedSettingsPage? = null
    private var editorPage: View? = null
    private var editorDarkMode = true
    private var editorFontSizeSetting = 4
    private var actionHeaderTitle: TextView? = null
    private var actionPinButton: Button? = null
    private var actionBookshelfButton: Button? = null
    private var actionProgressSlot: FrameLayout? = null
    private var currentDirectory: File? = null
    private var epubReturnDirectory: File? = null
    private var actionTargetFolder: File? = null
    private var readerGeneration = 0L
    private var themeMode = MiniThemeMode.DARK
    private var darkMode = true
    private var languageTag = "system"
    private var motionEnabled = true
    private var homeSwipePreview = true
    private var crownCustomEnabled = false
    private var crownMode = CrownMode.STANDARD
    private var usePublicLibrary = false
    private var activeFile: File? = null
    private var activeReader: FilePageReader? = null
    private var activeEpubBook: EpubBook? = null
    private var activeEpubChapter: EpubChapter? = null
    private var activeEpubContent: EpubChapterContent? = null
    private var epubJumpChar: Long? = null
    private var activeExternal = false
    private var externalSource: Uri? = null
    private var externalName = "document.txt"
    private var externalMimeType: String? = null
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
    private var loading = false
    private var fileOperationRunning = false
    private var programmaticPageChange = false
    private var awaitingStorageSettings = false
    private var refreshDirectoryOnResume = false
    private var immersiveReader = false
    private var activityDownGeneration = 0L

    private var editorDraft = ""
    private var editorCursor = 0
    private var editorSavedScrollY = 0

    private val storageRequestCode = 41
    private val importRequestCode = 42
    private val folderImportRequestCode = 43
    private val maxLoadedTextPages = 6
    private val draftMaxBytes = 4_000_000L
    private val sortModePrefKey = "doc_sort_mode"
    private val themeModePrefKey = "theme_mode"
    private val releasesUrl = "https://github.com/Mooncyer/MiniRead/releases"

    private lateinit var ui: MiniReadUi
    private val colors get() = ui.tokens.colors

    private val publicRootDirectory: File
        get() = File(Environment.getExternalStorageDirectory(), getString(R.string.library_directory))

    private val appPrivateRootDirectory: File
        get() = getExternalFilesDir(null) ?: filesDir

    private val rootDirectory: File
        get() = if (usePublicLibrary && hasPublicStorageAccess()) publicRootDirectory else appPrivateRootDirectory

    private val bookshelfDirectory: File
        get() = File(rootDirectory, DocumentFiles.BOOKSHELF_DIR_NAME)

    private val draftCacheFile: File
        get() = File(cacheDir, "editor_draft.tmp")

    private val isEpubReader: Boolean
        get() = activeEpubBook != null && activeEpubChapter != null

    private fun privateAppDirs(): List<File> = buildList {
        add(filesDir)
        add(cacheDir)
        if (Build.VERSION.SDK_INT >= 24) add(dataDir)
        externalCacheDir?.let(::add)
        getExternalFilesDir(null)?.let(::add)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        val sp = newBase.getSharedPreferences("miniread", MODE_PRIVATE)
        super.attachBaseContext(MiniThemeHelper.wrapLocaleContext(newBase, sp.getString("language", "system")))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("miniread", MODE_PRIVATE)
        themeMode = loadThemeMode()
        darkMode = MiniThemeHelper.resolveDark(themeMode, resources.configuration)
        languageTag = prefs.getString("language", "system") ?: "system"
        motionEnabled = prefs.getBoolean("motion_enabled", true)
        homeSwipePreview = prefs.getBoolean("home_swipe_preview", true)
        crownCustomEnabled = prefs.getBoolean("crown_custom_enabled", false)
        crownMode = CrownMode.entries.firstOrNull { it.name == prefs.getString("crown_mode", null) } ?: CrownMode.STANDARD
        usePublicLibrary = prefs.getBoolean("use_public_library", false)
        crown = CrownDispatcher(crownMode, prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8).toFloat())
        ui = MiniReadUi(this, darkMode)
        if (Build.VERSION.SDK_INT >= 29) {
            window.decorView.isForceDarkAllowed = false
        }
        root = MiniSwipeBackLayout(this, ui.tokens).apply {
            setBackgroundColor(Color.TRANSPARENT)
            fullScreenSwipeEnabled = true
            hapticFeedbackEnabledOnCommit = true
            callbacks = object : MiniSwipeBackCallbacks {
                override fun canSwipeBack(): Boolean = !fileOperationRunning && shouldInterceptBack()

                override fun resolveBackPreview(): View? = resolveBackPreviewView()

                override fun onSwipeBackCommitted(dragOffsetX: Float, previewView: View?) {
                    if (!fileOperationRunning) {
                        navigateBack()
                        if (previewView != null && previewView !== activePageView && previewView.parent === root) {
                            root.removeView(previewView)
                            previewView.translationX = 0f
                        }
                    }
                }

                override fun canSwipeToHome(): Boolean = !fileOperationRunning && !shouldInterceptBack() && homeSwipePreview

                override fun onSwipeToHomeCommitted(dragOffsetX: Float) {
                    MiniHomeExit.finishWithoutTransition(this@MainActivity, removeTask = true)
                }

                override fun canSwipeForward(): Boolean = !fileOperationRunning && canNavigateForward()

                override fun resolveForwardPreview(): View? = resolveForwardPreviewView()

                override fun onSwipeForwardCommitted(dragOffsetX: Float, previewView: View?, outgoingView: View?) {
                    if (fileOperationRunning) return
                    val reusedSettings = cachedSettingsPage?.takeIf { previewView === it.page && isSettingsCacheValid(it) }
                    if (screen == Screen.DIRECTORY && isHomeDirectory() && reusedSettings != null) {
                        flushProgressSave()
                        clearActionRefs()
                        screen = Screen.SETTINGS
                        immersiveReader = false
                        setSystemBarsHidden(false)
                        val oldView = outgoingView ?: activePageView
                        activePageView = reusedSettings.page
                        activeScrollView = reusedSettings.scroll
                        reusedSettings.page.setBackgroundColor(colors.background)
                        syncBackCallback()
                        syncCrownTarget()
                        if (motionEnabled && oldView != null && oldView !== reusedSettings.page) {
                            MiniTransitions.pushHorizontal(root, oldView, reusedSettings.page, ui.tokens)
                        } else {
                            mountPage(reusedSettings.page, NavTransition.NONE, reusedSettings.scroll)
                        }
                        return
                    }
                    navigateForward()
                }

                override fun isControlProtected(view: View, rawX: Float, rawY: Float): Boolean =
                    editorMode && view is EditText && view.hasSelection()
            }
        }
        setContentView(root)
        MiniWindowBars.configure(window, darkMode)
        MiniWindowBars.updateAppearance(window, darkMode)

        if (savedInstanceState != null && restoreInstanceState(savedInstanceState)) {
            syncBackCallback()
            return
        }
        cleanupOrphanedTempFiles()
        handleIntent(intent)
        if (!activeExternal) {
            ensureDirectoryAsync()
            showDirectory(effectiveDirectory(), NavTransition.NONE)
        }
        syncBackCallback()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        flushProgressSave()
        outState.putString("screen", screen.name)
        outState.putString("action_origin", actionOrigin.name)
        outState.putBoolean("editor_mode", editorMode)
        outState.putBoolean("active_external", activeExternal)
        outState.putString("external_source", externalSource?.toString())
        outState.putString("external_name", externalName)
        outState.putString("external_mime", externalMimeType)
        outState.putString("external_temp", externalTemp?.absolutePath)
        outState.putString("active_file", activeFile?.absolutePath)
        outState.putString("current_directory", effectiveDirectory().absolutePath)
        outState.putString("epub_return_directory", epubReturnDirectory?.absolutePath)
        outState.putString("active_epub_chapter_href", activeEpubChapter?.href)
        outState.putString("action_target_folder", actionTargetFolder?.absolutePath)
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
        externalMimeType = state.getString("external_mime")
        externalTemp = state.getString("external_temp")?.let(::File)?.takeIf { it.isFile }
        val filePath = state.getString("active_file")
        val restoredFile = filePath?.let(::File)?.takeIf { it.isFile }
        currentDirectory = state.getString("current_directory")?.let(::File)?.takeIf { it.isDirectory } ?: rootDirectory
        epubReturnDirectory = state.getString("epub_return_directory")?.let(::File)?.takeIf { it.isDirectory }
        actionTargetFolder = state.getString("action_target_folder")?.let(::File)?.takeIf { it.isDirectory }
        val restoredChapterHref = state.getString("active_epub_chapter_href")
        currentPageStart = state.getLong("current_page_start", 0L)
        editorMode = state.getBoolean("editor_mode", false)
        actionOrigin = state.getString("action_origin")?.let {
            runCatching { ActionOrigin.valueOf(it) }.getOrNull()
        } ?: ActionOrigin.READER
        val restoredScreen = state.getString("screen")?.let {
            runCatching { Screen.valueOf(it) }.getOrNull()
        } ?: Screen.DIRECTORY

        val isEpubFile = restoredFile != null && DocumentFiles.isEpubName(restoredFile.name)
        if (restoredFile != null) {
            activeFile = restoredFile
            if (!isEpubFile) activeReader = FilePageReader(restoredFile)
        } else {
            activeExternal = false
            editorMode = false
        }

        if (editorMode && restoredFile != null && !isEpubFile && state.getBoolean("has_editor_draft", false)) {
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
            awaitingStorageSettings -> showPermissionMessage(NavTransition.NONE)
            restoredScreen == Screen.SETTINGS -> showSettings(transition = NavTransition.NONE)
            restoredScreen == Screen.ACTIONS && actionTargetFolder != null -> {
                showFolderActions(actionTargetFolder!!, NavTransition.NONE)
            }
            restoredScreen == Screen.EPUB_CHAPTERS && restoredFile != null && isEpubFile -> {
                openEpubBook(restoredFile, epubReturnDirectory, transition = NavTransition.NONE)
            }
            restoredScreen == Screen.ACTIONS && restoredFile != null && isEpubFile -> {
                restoreEpubAndOpen(restoredFile, restoredChapterHref, openActions = true)
            }
            restoredScreen == Screen.READER && restoredFile != null && isEpubFile -> {
                restoreEpubAndOpen(restoredFile, restoredChapterHref, openActions = false)
            }
            restoredScreen == Screen.ACTIONS && restoredFile != null -> showActions(actionOrigin, NavTransition.NONE)
            restoredScreen == Screen.READER && restoredFile != null -> {
                if (editorMode) {
                    showEditor(editorDraft, editorCursor, editorSavedScrollY, transition = NavTransition.NONE)
                } else {
                    showReader(transition = NavTransition.NONE)
                }
            }
            else -> ensureStorageAndShowDirectory()
        }
        return true
    }

    private fun restoreEpubAndOpen(file: File, chapterHref: String?, openActions: Boolean) {
        val generation = ++readerGeneration
        val status = ui.components.status(MiniStatus.LOADING, displayTitle(file))
        val body = ui.column().apply { addView(status) }
        val scaffold = ui.scrollPage(displayTitle(file), body)
        mountPage(scaffold.page, NavTransition.NONE, scaffold.scroll)
        readExecutor.execute {
            val result = runCatching { EpubParser.parseMetadata(file) }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration) return@post
                val book = result.getOrNull()
                if (book == null) {
                    toast(getString(R.string.epub_parse_error))
                    if (activeExternal) finish() else showDirectory(effectiveDirectory(), NavTransition.SWAP)
                    return@post
                }
                activeEpubBook = book
                activeFile = file
                val chapter = chapterHref?.let { href -> book.chapters.firstOrNull { it.href == href } }
                if (openActions) {
                    activeEpubChapter = chapter
                    showActions(actionOrigin, NavTransition.SWAP)
                } else if (chapter != null) {
                    openEpubChapter(chapter, transition = NavTransition.SWAP)
                } else {
                    showEpubChapters(NavTransition.SWAP)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null && intent.action == Intent.ACTION_VIEW && intent.data != null) {
            setIntent(intent)
            handleIntent(intent)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        progressSaveScheduled = false
        clearActionProgress()
        dialogHost.release()
        if (::root.isInitialized) {
            root.cancelActiveDrag()
            for (i in 0 until root.childCount) {
                MiniTransitions.cancelAndReset(root.getChildAt(i))
            }
        }
        backDispatcher.unregister()
        crown.target = null
        readExecutor.shutdownNow()
        clearAllPageCaches()
        characterIndex = null
        if (isFinishing) {
            deleteExternalTemp()
            deleteDraftCache()
            deleteEpubImageCache()
        }
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        if (::root.isInitialized) root.cancelActiveDrag()
        trimOffscreenCaches()
        if (screen == Screen.DIRECTORY && !activeExternal) refreshDirectoryOnResume = true
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_RUNNING_LOW) {
            trimOffscreenCaches()
            characterIndex = null
        }
    }

    private fun trimOffscreenCaches() {
        val iter = directoryCaches.iterator()
        while (iter.hasNext()) {
            val entry = iter.next().value
            if (entry.page !== activePageView) iter.remove()
        }
        if (cachedEpubChapters?.page !== activePageView) cachedEpubChapters = null
        if (cachedEpubReader?.page !== activePageView && screen != Screen.ACTIONS) cachedEpubReader = null
        if (cachedTextReader?.page !== activePageView && screen != Screen.ACTIONS) cachedTextReader = null
        if (cachedSettingsPage?.page !== activePageView && !isSettingsScreen(screen)) cachedSettingsPage = null
    }

    override fun onResume() {
        super.onResume()
        if (awaitingStorageSettings) {
            awaitingStorageSettings = false
            refreshDirectoryOnResume = false
            if (hasPublicStorageAccess()) {
                usePublicLibrary = true
                prefs.edit().putBoolean("use_public_library", true).apply()
                currentDirectory = null
                clearAllPageCaches()
                toast(getString(R.string.public_library_granted))
            } else {
                usePublicLibrary = false
                prefs.edit().putBoolean("use_public_library", false).apply()
                toast(getString(R.string.public_library_missing))
            }
            if (!activeExternal) {
                ensureDirectoryAsync()
                showDirectory(effectiveDirectory(), NavTransition.NONE)
            }
        } else if (refreshDirectoryOnResume && screen == Screen.DIRECTORY &&
            !fileOperationRunning && !activeExternal
        ) {
            refreshDirectoryOnResume = false
            showDirectory(effectiveDirectory(), NavTransition.NONE)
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

    @Deprecated("Fallback for API < 33; API 33+ uses OnBackInvokedDispatcher.")
    override fun onBackPressed() {
        if (!backDispatcher.handleLegacyBack(shouldInterceptBack())) {
            MiniHomeExit.finishWithoutTransition(this, removeTask = true)
        }
    }

    private fun shouldInterceptBack(): Boolean = when {
        screen == Screen.DIRECTORY && isHomeDirectory() -> false
        screen == Screen.EPUB_CHAPTERS && activeExternal -> false
        screen == Screen.READER && !editorMode && activeExternal -> false
        else -> true
    }

    private fun isSettingsScreen(s: Screen): Boolean =
        s == Screen.SETTINGS || s == Screen.SETTINGS_APPEARANCE || s == Screen.SETTINGS_CROWN ||
            s == Screen.SETTINGS_LANGUAGE || s == Screen.SETTINGS_LIBRARY || s == Screen.ABOUT

    private fun canNavigateForward(): Boolean = when (screen) {
        Screen.DIRECTORY -> isHomeDirectory()
        Screen.EPUB_CHAPTERS, Screen.READER -> true
        else -> false
    }

    private fun syncBackCallback() {
        backDispatcher.sync(shouldInterceptBack())
    }

    private fun syncCrownTarget() {
        val targetMode = crownMode
        val sensitivity = prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8).toFloat()
        if (crown.mode != targetMode) {
            crown = CrownDispatcher(targetMode, sensitivity)
        } else if (crown.pixelsPerUnit != sensitivity) {
            crown.pixelsPerUnit = sensitivity
        }
        val target = when {
            !crownCustomEnabled || dialogHost.isShowing -> null
            screen == Screen.ACTIONS && actionProgress != null -> null
            screen == Screen.READER -> if (editorMode) editorScroll else readerScroll
            else -> activeScrollView
        }
        crown.target = target
        if (target == null) crown.reset()
    }

    private fun isSettingsCacheValid(cache: CachedSettingsPage): Boolean =
        cache.darkMode == darkMode &&
            cache.languageTag == languageTag &&
            cache.libraryPublic == (usePublicLibrary && hasPublicStorageAccess()) &&
            cache.crownCustomEnabled == crownCustomEnabled &&
            cache.crownMode == crownMode &&
            cache.crownSensitivity == prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8) &&
            cache.fontSizeSetting == prefs.getInt("font_size", 4)

    private fun obtainSettingsPreviewPage(): CachedSettingsPage {
        val existing = cachedSettingsPage
        if (existing != null && isSettingsCacheValid(existing) && existing.page !== activePageView) {
            return existing
        }
        return buildSettingsCache().also { cachedSettingsPage = it }
    }

    private fun buildSettingsCache(): CachedSettingsPage {
        val body = ui.column()
        val themeSummary = getString(
            when (themeMode) {
                MiniThemeMode.DARK -> R.string.dark_mode
                MiniThemeMode.LIGHT -> R.string.light_mode
                MiniThemeMode.SYSTEM -> R.string.follow_system
            },
        )
        val fontSizeSetting = prefs.getInt("font_size", 4)
        val fontSp = fontSizeSp(fontSizeSetting).toInt()
        val crownSpeed = prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8)
        val crownSummary = if (!crownCustomEnabled) {
            getString(R.string.crown_summary_native, fontSp)
        } else {
            val modeShort = getString(
                when (crownMode) {
                    CrownMode.STANDARD -> R.string.crown_mode_standard_short
                    CrownMode.VERTICAL_WHEEL -> R.string.crown_mode_wheel_short
                    CrownMode.ROTARY_ENCODER -> R.string.crown_mode_rotary_short
                },
            )
            getString(R.string.crown_summary_custom, modeShort, crownSpeed, fontSp)
        }
        val langSummary = when (languageTag) {
            "zh" -> getString(R.string.lang_zh)
            "en" -> getString(R.string.lang_en)
            else -> getString(R.string.lang_system)
        }
        val libraryPublic = usePublicLibrary && hasPublicStorageAccess()
        val librarySummary = getString(
            if (libraryPublic) R.string.library_mode_public else R.string.library_mode_app_private,
        )
        val versionSummary = currentVersionLabel()
        body.addView(ui.settingsEntryRow(getString(R.string.section_appearance), themeSummary) {
            showAppearanceSettings(transition = NavTransition.PUSH)
        })
        body.addView(ui.settingsEntryRow(getString(R.string.section_crown), crownSummary) {
            showCrownSettings(transition = NavTransition.PUSH)
        })
        body.addView(ui.settingsEntryRow(getString(R.string.section_language), langSummary) {
            showLanguageSettings(transition = NavTransition.PUSH)
        })
        body.addView(ui.settingsEntryRow(getString(R.string.section_library), librarySummary) {
            showLibrarySettings(transition = NavTransition.PUSH)
        })
        body.addView(ui.settingsEntryRow(getString(R.string.section_about), versionSummary) {
            showAboutPage(transition = NavTransition.PUSH)
        })
        val scaffold = ui.scrollPage(
            title = getString(R.string.settings),
            body = body,
            leadingAction = ui.backIconButton { navigateBack() },
            onTitleClick = { navigateBack() },
        )
        scaffold.page.setBackgroundColor(colors.background)
        return CachedSettingsPage(
            page = scaffold.page,
            scroll = scaffold.scroll,
            darkMode = darkMode,
            languageTag = languageTag,
            libraryPublic = libraryPublic,
            crownCustomEnabled = crownCustomEnabled,
            crownMode = crownMode,
            crownSensitivity = crownSpeed,
            fontSizeSetting = fontSizeSetting,
        )
    }

    /** Side-effect-free preview of ACTIONS for right-to-left drag without mutating reading state. */
    private fun buildActionsPreviewView(): View? {
        val previewOrigin = when {
            editorMode -> ActionOrigin.EDITOR
            screen == Screen.EPUB_CHAPTERS -> ActionOrigin.EPUB_CHAPTERS
            screen == Screen.READER -> ActionOrigin.READER
            else -> return null
        }
        val isEpub = activeFile?.let { DocumentFiles.isEpubName(it.name) } == true || activeEpubBook != null
        val file = activeFile
        val epubBook = activeEpubBook
        val epubChapter = activeEpubChapter
        val body = ui.column()
        val components = ui.components
        if (isEpub && epubBook != null && epubChapter != null && previewOrigin == ActionOrigin.READER) {
            if (epubChapter.index < epubBook.chapters.lastIndex) {
                body.addView(components.button(getString(R.string.epub_next_chapter), MiniButtonStyle.SECONDARY) {})
            }
            if (epubChapter.index > 0) {
                body.addView(components.button(getString(R.string.epub_prev_chapter), MiniButtonStyle.SECONDARY) {})
            }
        }
        if (activeExternal) {
            body.addView(components.button(getString(R.string.import_to_notes)) {})
            val source = externalSource
            if (source != null) {
                val cap = ExternalUriSupport.evaluateDeleteCapability(this, source, privateAppDirs())
                val canDelete = cap == ExternalDeleteCapability.SAF_DELETE ||
                    cap == ExternalDeleteCapability.MEDIA_STORE ||
                    cap == ExternalDeleteCapability.DIRECT_FILE
                body.addView(components.button(getString(R.string.delete_original), MiniButtonStyle.DANGER) {}.apply {
                    isEnabled = canDelete
                })
                if (!canDelete) {
                    body.addView(TextView(ui.widgetContext).apply {
                        text = getString(R.string.delete_original_readonly)
                        textSize = ui.tokens.dimensions.captionSp.toFloat()
                        setTextColor(colors.muted)
                        setPaddingRelative(ui.tokens.dimensions.spaceMd.dp(), 0, ui.tokens.dimensions.spaceMd.dp(), 0)
                    })
                }
            }
        } else if (editorMode) {
            body.addView(components.button(getString(R.string.exit_edit)) {})
            body.addView(components.button(getString(R.string.insert_newline), MiniButtonStyle.SECONDARY) {})
        } else if (file != null) {
            val pinLabel = getString(if (isPinned(file)) R.string.unpin else R.string.pin_to_top)
            body.addView(components.button(pinLabel, MiniButtonStyle.SECONDARY) {})
            val shelfLabel = getString(if (isInBookshelf(file)) R.string.remove_from_bookshelf else R.string.add_to_bookshelf)
            body.addView(components.button(shelfLabel, MiniButtonStyle.SECONDARY) {})
            body.addView(components.button(getString(R.string.rename), MiniButtonStyle.SECONDARY) {})
            if (!isEpub) body.addView(components.button(getString(R.string.edit)) {})
            body.addView(components.button(getString(R.string.delete), MiniButtonStyle.DANGER) {})
        }
        val title = when {
            isEpub && epubBook != null && epubChapter != null && previewOrigin == ActionOrigin.READER -> chapterTitle(epubChapter)
            isEpub && epubBook != null -> epubBook.title
            file != null -> displayTitle(file)
            else -> externalName
        }
        return ui.scrollPage(
            title = title,
            body = body,
            leadingAction = ui.backIconButton {},
        ).page.also { it.setBackgroundColor(colors.background) }
    }

    private fun resolveForwardPreviewView(): View? = when {
        screen == Screen.DIRECTORY && isHomeDirectory() -> obtainSettingsPreviewPage().page
        screen == Screen.EPUB_CHAPTERS || screen == Screen.READER -> buildActionsPreviewView()
        else -> null
    }

    private fun resolveBackPreviewView(): View? {
        return when (screen) {
            Screen.DIRECTORY -> if (!isHomeDirectory()) directoryCaches[rootDirectory.absolutePath]?.page else null
            Screen.SETTINGS -> directoryCaches[effectiveDirectory().absolutePath]?.page
            Screen.SETTINGS_APPEARANCE, Screen.SETTINGS_CROWN, Screen.SETTINGS_LANGUAGE, Screen.SETTINGS_LIBRARY, Screen.ABOUT ->
                obtainSettingsPreviewPage().page
            Screen.EPUB_CHAPTERS -> if (!activeExternal) {
                directoryCaches[(epubReturnDirectory ?: effectiveDirectory()).absolutePath]?.page
            } else null
            Screen.READER -> when {
                isEpubReader -> cachedEpubChapters?.page
                !activeExternal -> directoryCaches[effectiveDirectory().absolutePath]?.page
                else -> null
            }
            Screen.ACTIONS -> {
                if (actionTargetFolder != null) {
                    directoryCaches[effectiveDirectory().absolutePath]?.page
                } else {
                    when (actionOrigin) {
                        ActionOrigin.DIRECTORY -> directoryCaches[effectiveDirectory().absolutePath]?.page
                        ActionOrigin.EPUB_CHAPTERS -> cachedEpubChapters?.page
                        ActionOrigin.READER -> if (isEpubReader) cachedEpubReader?.page else cachedTextReader?.page
                        ActionOrigin.EDITOR -> editorPage
                    }
                }
            }
        }?.takeIf { it !== activePageView }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (fileOperationRunning) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            activityDownGeneration = readerGeneration
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP &&
            screen == Screen.READER && !editorMode && activityDownGeneration == readerGeneration
        ) {
            flushProgressSave()
        }
        return handled
    }

    private fun routeHorizontalSwipe(direction: Int) {
        if (fileOperationRunning) return
        if (editorMode && screen == Screen.READER) {
            if (direction < 0) showActions(ActionOrigin.EDITOR, NavTransition.PUSH) else finishEditingToDirectory()
            return
        }
        if (direction > 0) navigateBack() else navigateForward()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val rotary = if (event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                event.getAxisValue(MotionEvent.AXIS_SCROLL)
            } else 0f
            val delta = when (crownMode) {
                CrownMode.VERTICAL_WHEEL -> if (vertical.isFinite() && vertical != 0f) vertical else 0f
                CrownMode.ROTARY_ENCODER -> if (rotary.isFinite() && rotary != 0f) rotary else 0f
                CrownMode.STANDARD -> when {
                    vertical.isFinite() && vertical != 0f -> vertical
                    rotary.isFinite() && rotary != 0f -> rotary
                    else -> 0f
                }
            }
            val progress = actionProgress
            if (screen == Screen.ACTIONS && progress != null && !dialogHost.isShowing && delta != 0f) {
                val setting = prefs.getInt("crown_sensitivity", 4).coerceIn(1, 8)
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
            if (crownCustomEnabled && !dialogHost.isShowing) {
                val handled = crown.dispatch(event)
                if (!handled && !editorMode && !isEpubReader && screen == Screen.READER && delta != 0f) {
                    val scroll = readerScroll
                    if (scroll != null) {
                        if (delta > 0f && !scroll.canScrollVertically(-1)) loadPreviousPageIfNeeded()
                        else if (delta < 0f && !scroll.canScrollVertically(1)) loadNextPageIfNeeded()
                    }
                }
                return handled || super.dispatchGenericMotionEvent(event)
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == storageRequestCode) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                usePublicLibrary = true
                prefs.edit().putBoolean("use_public_library", true).apply()
                currentDirectory = null
                clearAllPageCaches()
                toast(getString(R.string.public_library_granted))
            } else {
                usePublicLibrary = false
                prefs.edit().putBoolean("use_public_library", false).apply()
                toast(getString(R.string.public_library_missing))
            }
            ensureDirectoryAsync()
            showDirectory(effectiveDirectory(), NavTransition.NONE)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == importRequestCode && resultCode == RESULT_OK && data?.data != null) {
            copyUriToLibrary(data.data!!)
        } else if (requestCode == folderImportRequestCode && resultCode == RESULT_OK && data?.data != null) {
            importTreeToLibrary(data.data!!)
        }
    }

    private fun handleIntent(incoming: Intent) {
        if (incoming.action == Intent.ACTION_VIEW && incoming.data != null) {
            val uri = incoming.data!!
            if (!ExternalUriSupport.isSafeIncomingUri(uri, privateAppDirs())) {
                toast(getString(R.string.read_error))
                return
            }
            activeExternal = true
            externalSource = uri
            externalMimeType = incoming.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
            val queriedName = queryDisplayName(uri)
            val fallbackName = if (isEpubMimeType(externalMimeType)) "book.epub" else "document.txt"
            externalName = DocumentFiles.sanitizeFileName(queriedName, fallbackName)
            openExternalDocument(uri)
        }
    }

    private fun isEpubMimeType(mime: String?): Boolean =
        mime?.equals("application/epub+zip", ignoreCase = true) == true

    private fun hasPublicStorageAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager()
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureDirectoryAsync() {
        val dir = rootDirectory
        val shelf = bookshelfDirectory
        readExecutor.execute {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                if (!shelf.exists()) shelf.mkdirs()
            }
        }
    }

    private fun effectiveDirectory(): File = currentDirectory ?: rootDirectory

    private fun isSameDir(a: File?, b: File?): Boolean {
        if (a == null || b == null) return false
        return runCatching { a.canonicalFile == b.canonicalFile }.getOrDefault(a.absolutePath == b.absolutePath)
    }

    private fun isHomeDirectory(dir: File = effectiveDirectory()): Boolean = isSameDir(dir, rootDirectory)

    private fun isInBookshelf(file: File): Boolean =
        runCatching { file.canonicalFile.parentFile == bookshelfDirectory.canonicalFile }.getOrDefault(false)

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

    private fun showPublicLibraryAccessDialog() {
        val cmd = getString(R.string.public_library_adb_cmd)
        val message = "${getString(R.string.public_library_tip)}\n\n$cmd"
        val actions = buildList {
            add(MiniAction(getString(R.string.open_permission_settings), MiniButtonStyle.PRIMARY) {
                if (Build.VERSION.SDK_INT >= 30) {
                    if (!launchAllFilesAccessSettings()) {
                        toast(getString(R.string.link_open_error))
                    }
                } else {
                    val missing = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                    if (missing.isNotEmpty()) {
                        requestPermissions(missing.toTypedArray(), storageRequestCode)
                    } else {
                        usePublicLibrary = true
                        prefs.edit().putBoolean("use_public_library", true).apply()
                        currentDirectory = null
                        clearAllPageCaches()
                        showLibrarySettings(transition = NavTransition.NONE)
                    }
                }
            })
            add(MiniAction(getString(R.string.copy_command), MiniButtonStyle.SECONDARY) {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.use_public_library), cmd))
                toast(getString(R.string.copied))
            })
            add(MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) {})
        }
        showTrackedDialog(
            ui.components.dialog(
                title = getString(R.string.use_public_library),
                message = message,
                actions = actions,
                style = MiniConfirmStyle.CARD,
            ),
        )
    }

    private fun ensureStorageAndShowDirectory() {
        if (activeExternal) return
        ensureDirectoryAsync()
        showDirectory(effectiveDirectory(), NavTransition.NONE)
    }

    private fun showPermissionMessage(transition: NavTransition = NavTransition.NONE) {
        usePublicLibrary = false
        prefs.edit().putBoolean("use_public_library", false).apply()
        currentDirectory = null
        ensureDirectoryAsync()
        showDirectory(appPrivateRootDirectory, transition)
    }

    private fun clearActionRefs() {
        actionHeaderTitle = null
        actionPinButton = null
        actionBookshelfButton = null
        actionProgressSlot = null
    }

    private fun clearReaderAndBookCaches() {
        cachedEpubChapters = null
        cachedEpubReader = null
        cachedTextReader = null
    }

    private fun clearAllPageCaches() {
        directoryCaches.clear()
        clearReaderAndBookCaches()
        cachedSettingsPage = null
        editorPage = null
    }

    private fun showDirectory(directory: File = effectiveDirectory(), transition: NavTransition = NavTransition.NONE) {
        flushProgressSave()
        clearActionProgress()
        clearActionRefs()
        clearReaderAndBookCaches()
        characterIndex = null
        readerJumpByte = null
        epubJumpChar = null
        actionTargetFolder = null
        activeEpubBook = null
        activeEpubChapter = null
        activeEpubContent = null
        screen = Screen.DIRECTORY
        actionOrigin = ActionOrigin.DIRECTORY
        currentDirectory = directory
        val isHome = isHomeDirectory(directory)
        val generation = ++readerGeneration
        loading = false
        activeReader = null
        activeFile = null
        readerScroll = null
        readerPageColumn = null
        editorScroll = null
        editorPage = null
        editor = null
        immersiveReader = false
        setSystemBarsHidden(false)
        editorMode = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val dirKey = directory.absolutePath
        val sortMode = currentSortMode()
        val cached = directoryCaches[dirKey]?.takeIf { it.darkMode == darkMode }
        val reusedCache = cached != null
        val previousSortMode = cached?.sortMode
        val pageEntry = cached ?: run {
            val list = ui.column()
            val scaffold = if (isHome) {
                val settings = ui.components.iconButton(
                    getDrawable(R.drawable.ic_settings)!!,
                    getString(R.string.settings),
                ) { showSettings(transition = NavTransition.PUSH) }
                ui.scrollPage(
                    title = getString(R.string.app_name),
                    body = list,
                    action = settings,
                    onTitleClick = { MiniHomeExit.finishWithoutTransition(this, removeTask = true) },
                ).also { scaffold ->
                    ((scaffold.header as? LinearLayout)?.getChildAt(0) as? TextView)?.contentDescription =
                        getString(R.string.exit_app)
                }
            } else {
                val back = ui.backIconButton { showDirectory(rootDirectory, NavTransition.POP) }
                val folderTitle = if (isSameDir(directory, bookshelfDirectory)) getString(R.string.bookshelf) else directory.name
                ui.scrollPage(
                    title = folderTitle,
                    body = list,
                    leadingAction = back,
                    onTitleClick = { showDirectory(rootDirectory, NavTransition.POP) },
                )
            }
            CachedDirectoryPage(
                path = dirKey,
                darkMode = darkMode,
                sortMode = sortMode,
                page = scaffold.page,
                scroll = scaffold.scroll,
                list = list,
                snapshot = emptyList(),
            ).also { directoryCaches[dirKey] = it }
        }
        val list = pageEntry.list

        var transitionSettled = !reusedCache || transition != NavTransition.POP
        var pendingApply: (() -> Unit)? = null
        mountPage(pageEntry.page, transition, pageEntry.scroll) {
            transitionSettled = true
            if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.DIRECTORY) return@mountPage
            pendingApply?.invoke()
            pendingApply = null
        }

        val dir = directory
        val shelfDir = bookshelfDirectory
        val prefsSnapshot = prefs.all
        val shelfLabel = getString(R.string.bookshelf)
        readExecutor.execute {
            val result = runCatching {
                if (!dir.exists()) dir.mkdirs()
                if (!shelfDir.exists()) shelfDir.mkdirs()
                val fileEntries = dir.listFiles { file ->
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
                val allEntries = if (isHome) {
                    val shelfCount = shelfDir.listFiles { file ->
                        file.isFile && DocumentFiles.isSupportedDocumentName(file.name)
                    }?.size ?: 0
                    val shelfPath = shelfDir.absolutePath
                    val shelfEntry = DirectoryEntry(
                        file = shelfDir,
                        length = 0L,
                        lastModified = shelfDir.lastModified(),
                        lastOpened = (prefsSnapshot[ReadingPrefKeys.lastOpened(shelfPath)] as? Long) ?: 0L,
                        pinnedAt = (prefsSnapshot[ReadingPrefKeys.pinnedAt(shelfPath)] as? Long) ?: 0L,
                        isFolder = true,
                        folderItemCount = shelfCount,
                    )
                    fileEntries + shelfEntry
                } else {
                    fileEntries
                }
                DocumentSorting.sort(allEntries, sortMode) { entry ->
                    SortableDocument(
                        name = if (entry.isFolder) shelfLabel else entry.file.name,
                        length = entry.length,
                        lastModified = entry.lastModified,
                        lastOpened = entry.lastOpened,
                        pinnedAt = entry.pinnedAt,
                        isFolder = entry.isFolder,
                    )
                }
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.DIRECTORY) {
                    return@post
                }
                val entries = result.getOrNull()
                if (entries == null) {
                    if (usePublicLibrary && !hasPublicStorageAccess()) {
                        showPermissionMessage(NavTransition.NONE)
                    } else if (list.childCount == 0) {
                        list.addView(ui.components.status(MiniStatus.ERROR, getString(R.string.storage_error)))
                    }
                    return@post
                }
                val newSnapshot = entries.map { entry ->
                    DirectorySnapshotItem(
                        path = entry.file.absolutePath,
                        name = entry.file.name,
                        length = entry.length,
                        lastModified = entry.lastModified,
                        lastOpened = entry.lastOpened,
                        pinnedAt = entry.pinnedAt,
                        isFolder = entry.isFolder,
                        folderItemCount = entry.folderItemCount,
                    )
                }
                if (reusedCache && previousSortMode == sortMode && newSnapshot == pageEntry.snapshot) {
                    return@post
                }
                val applyEntries = {
                    val savedY = pageEntry.scroll.scrollY
                    pageEntry.sortMode = sortMode
                    pageEntry.snapshot = newSnapshot
                    list.removeAllViews()
                    if (entries.isEmpty()) {
                        val emptyTitle = if (isHome) getString(R.string.empty) else getString(R.string.bookshelf_empty)
                        val emptyDetail = if (isHome) getString(R.string.no_documents) else getString(R.string.bookshelf_empty_hint)
                        list.addView(ui.components.status(MiniStatus.EMPTY, emptyTitle, emptyDetail))
                    } else {
                        entries.forEach { entry ->
                            list.addView(
                                if (entry.isFolder) folderRow(entry) else documentRow(entry),
                                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
                            )
                        }
                    }
                    if (reusedCache && savedY > 0) {
                        pageEntry.scroll.post {
                            if (activeScrollView === pageEntry.scroll) pageEntry.scroll.scrollTo(0, savedY)
                        }
                    }
                }
                if (transitionSettled) {
                    applyEntries()
                } else {
                    pendingApply = applyEntries
                }
            }
        }
    }

    private fun showSettings(scrollY: Int = 0, transition: NavTransition = NavTransition.FADE) {
        flushProgressSave()
        clearActionRefs()
        screen = Screen.SETTINGS
        immersiveReader = false
        setSystemBarsHidden(false)
        val cache = buildSettingsCache().also { cachedSettingsPage = it }
        mountPage(cache.page, transition, cache.scroll)
        MiniScrollState.restore(cache.scroll, scrollY) { activeScrollView === cache.scroll }
    }

    private fun showAppearanceSettings(scrollY: Int = 0, transition: NavTransition = NavTransition.PUSH) {
        screen = Screen.SETTINGS_APPEARANCE
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val components = ui.components
        val themeOptions = listOf(
            MiniThemeMode.DARK to R.string.dark_mode,
            MiniThemeMode.LIGHT to R.string.light_mode,
            MiniThemeMode.SYSTEM to R.string.follow_system,
        )
        val selectedThemeIndex = themeOptions.indexOfFirst { (mode, _) -> mode == themeMode }.coerceAtLeast(0)
        body.addView(
            components.radioGroup(
                options = themeOptions.map { (_, label) -> getString(label) },
                selectedIndex = selectedThemeIndex,
            ) { index ->
                setThemeMode(themeOptions[index].first)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )
        body.addView(components.motionSwitchRow(getString(R.string.motion_enabled), motionEnabled) { enabled ->
            motionEnabled = enabled
            prefs.edit().putBoolean("motion_enabled", enabled).apply()
        })
        body.addView(components.motionSwitchRow(getString(R.string.home_swipe_preview), homeSwipePreview) { enabled ->
            homeSwipePreview = enabled
            prefs.edit().putBoolean("home_swipe_preview", enabled).apply()
        })
        val scaffold = ui.scrollPage(
            title = getString(R.string.section_appearance),
            body = body,
            leadingAction = ui.backIconButton { showSettings(transition = NavTransition.POP) },
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
        MiniScrollState.restore(scaffold.scroll, scrollY) { activeScrollView === scaffold.scroll }
    }

    private fun showCrownSettings(transition: NavTransition = NavTransition.PUSH) {
        screen = Screen.SETTINGS_CROWN
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val components = ui.components
        body.addView(components.seekRow(
            getString(R.string.font_label), 0..12, prefs.getInt("font_size", 4),
            valueText = { fontSizeSp(it).toInt().toString() },
        ) { prefs.edit().putInt("font_size", it).apply() })
        val modes = listOf(CrownMode.STANDARD, CrownMode.VERTICAL_WHEEL, CrownMode.ROTARY_ENCODER)
        val modeGroup = components.radioGroup(
            listOf(
                getString(R.string.crown_mode_standard),
                getString(R.string.crown_mode_wheel),
                getString(R.string.crown_mode_rotary),
            ),
            modes.indexOf(crownMode).coerceAtLeast(0),
        ) { idx ->
            crownMode = modes[idx]
            prefs.edit().putString("crown_mode", crownMode.name).apply()
            syncCrownTarget()
        }.apply { isEnabled = crownCustomEnabled }
        val speedRow = components.seekRow(
            getString(R.string.crown_sensitivity), 1..8, prefs.getInt("crown_sensitivity", 4),
        ) {
            prefs.edit().putInt("crown_sensitivity", it).apply()
            syncCrownTarget()
        }.apply { isEnabled = crownCustomEnabled }
        body.addView(components.motionSwitchRow(getString(R.string.crown_custom_enabled), crownCustomEnabled) { enabled ->
            crownCustomEnabled = enabled
            modeGroup.isEnabled = enabled
            speedRow.isEnabled = enabled
            prefs.edit().putBoolean("crown_custom_enabled", enabled).apply()
            syncCrownTarget()
        })
        body.addView(modeGroup)
        body.addView(speedRow)
        val scaffold = ui.scrollPage(
            title = getString(R.string.section_crown),
            body = body,
            leadingAction = ui.backIconButton { showSettings(transition = NavTransition.POP) },
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun showLanguageSettings(transition: NavTransition = NavTransition.PUSH) {
        screen = Screen.SETTINGS_LANGUAGE
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val options = listOf("system", "zh", "en")
        body.addView(ui.components.radioGroup(
            listOf(getString(R.string.lang_system), getString(R.string.lang_zh), getString(R.string.lang_en)),
            options.indexOf(languageTag).coerceAtLeast(0),
        ) { idx ->
            val next = options[idx]
            if (next != languageTag) {
                languageTag = next
                prefs.edit().putString("language", next).apply()
                recreate()
            }
        })
        val scaffold = ui.scrollPage(
            title = getString(R.string.section_language),
            body = body,
            leadingAction = ui.backIconButton { showSettings(transition = NavTransition.POP) },
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun showLibrarySettings(transition: NavTransition = NavTransition.PUSH) {
        screen = Screen.SETTINGS_LIBRARY
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val components = ui.components
        body.addView(components.button(getString(R.string.import_document)) { launchImporter() })
        body.addView(components.button(getString(R.string.import_folder), MiniButtonStyle.SECONDARY) { launchFolderImporter() })
        body.addView(components.button(getString(R.string.new_document), MiniButtonStyle.SECONDARY) { showNewDocumentDialog() })
        lateinit var sortButton: Button
        sortButton = components.button(
            getString(R.string.sort_mode_value, sortModeLabel(currentSortMode())),
            MiniButtonStyle.SECONDARY,
        ) {
            val next = currentSortMode().next()
            prefs.edit().putString(sortModePrefKey, next.prefValue).apply()
            sortButton.text = getString(R.string.sort_mode_value, sortModeLabel(next))
        }
        body.addView(sortButton)
        body.addView(components.sectionHeader(getString(R.string.library_mode_public)))
        val publicActive = usePublicLibrary && hasPublicStorageAccess()
        lateinit var publicSwitch: mini.ui.MiniMotionSwitchRow
        publicSwitch = components.motionSwitchRow(getString(R.string.use_public_library), publicActive) { enabled ->
            if (!enabled) {
                usePublicLibrary = false
                prefs.edit().putBoolean("use_public_library", false).apply()
                currentDirectory = null
                clearAllPageCaches()
                ensureDirectoryAsync()
                showLibrarySettings(transition = NavTransition.NONE)
            } else if (hasPublicStorageAccess()) {
                usePublicLibrary = true
                prefs.edit().putBoolean("use_public_library", true).apply()
                currentDirectory = null
                clearAllPageCaches()
                ensureDirectoryAsync()
                showLibrarySettings(transition = NavTransition.NONE)
            } else {
                publicSwitch.isChecked = false
                showPublicLibraryAccessDialog()
            }
        }
        body.addView(publicSwitch)
        body.addView(TextView(ui.widgetContext).apply {
            text = "${getString(R.string.storage_path_label, rootDirectory.absolutePath)}\n${getString(R.string.public_library_tip)}\n${getString(R.string.public_library_adb_cmd)}"
            textSize = ui.tokens.dimensions.captionSp.toFloat()
            setTextColor(colors.muted)
            setPaddingRelative(ui.tokens.dimensions.spaceMd.dp(), 0, ui.tokens.dimensions.spaceMd.dp(), ui.tokens.dimensions.spaceXs.dp())
        })
        body.addView(components.button(getString(R.string.copy_command), MiniButtonStyle.SECONDARY) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.use_public_library), getString(R.string.public_library_adb_cmd)))
            toast(getString(R.string.copied))
        })
        val scaffold = ui.scrollPage(
            title = getString(R.string.section_library),
            body = body,
            leadingAction = ui.backIconButton { showSettings(transition = NavTransition.POP) },
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun showAboutPage(transition: NavTransition = NavTransition.PUSH) {
        screen = Screen.ABOUT
        immersiveReader = false
        setSystemBarsHidden(false)
        val body = ui.column()
        val d = ui.tokens.dimensions
        val pad = d.spaceMd.dp()
        val card = ui.column(d.spaceXs).apply {
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = d.radius.dp().toFloat()
                setColor(this@MainActivity.colors.surface)
            }
            addView(TextView(ui.widgetContext).apply {
                text = getString(R.string.app_name)
                textSize = d.bodySp.toFloat()
                setTextColor(colors.onSurface)
                setTypeface(typeface, Typeface.BOLD)
            })
            listOf(
                currentVersionLabel(),
                getString(R.string.about_framework),
                getString(R.string.about_package, packageName),
                getString(R.string.about_license),
                getString(R.string.about_privacy),
            ).forEach { line ->
                addView(TextView(ui.widgetContext).apply {
                    text = line
                    textSize = d.captionSp.toFloat()
                    setTextColor(colors.muted)
                })
            }
        }
        body.addView(card)
        body.addView(ui.components.button(getString(R.string.check_updates)) {
            openReleasesPage()
        })
        val scaffold = ui.scrollPage(
            title = getString(R.string.section_about),
            body = body,
            leadingAction = ui.backIconButton { showSettings(transition = NavTransition.POP) },
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun openEpubBook(file: File, returnDir: File?, transition: NavTransition = NavTransition.PUSH) {
        flushProgressSave()
        clearActionProgress()
        clearActionRefs()
        clearReaderAndBookCaches()
        characterIndex = null
        readerJumpByte = null
        epubJumpChar = null
        actionTargetFolder = null
        activeEpubChapter = null
        activeEpubContent = null
        activeReader = null
        activeFile = file
        epubReturnDirectory = returnDir
        screen = Screen.EPUB_CHAPTERS
        immersiveReader = false
        setSystemBarsHidden(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val generation = ++readerGeneration

        val loadingBody = ui.column().apply {
            addView(ui.components.status(MiniStatus.LOADING, displayTitle(file)))
        }
        val loadingScaffold = ui.scrollPage(
            title = displayTitle(file),
            body = loadingBody,
            leadingAction = ui.backIconButton { navigateBack() },
            onTitleClick = { navigateBack() },
        )
        mountPage(loadingScaffold.page, transition, loadingScaffold.scroll)

        readExecutor.execute {
            val result = runCatching { EpubParser.parseMetadata(file) }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.EPUB_CHAPTERS) {
                    return@post
                }
                val book = result.getOrNull()
                if (book == null) {
                    val err = result.exceptionOrNull()
                    toast(
                        getString(
                            when (err) {
                                is EpubDrmException -> R.string.epub_drm_error
                                is EpubTooLargeException -> R.string.epub_too_large
                                else -> R.string.epub_parse_error
                            },
                        ),
                    )
                    if (activeExternal) {
                        finish()
                    } else {
                        showDirectory(epubReturnDirectory ?: effectiveDirectory(), NavTransition.POP)
                    }
                    return@post
                }
                activeEpubBook = book
                showEpubChapters(NavTransition.SWAP)
            }
        }
    }

    private fun formatEpubContinueLabel(bookPath: String, chapter: EpubChapter): String {
        val savedChar = prefs.getLong(ReadingPrefKeys.epubChapterChar(bookPath, chapter.href), 0L)
        val savedTotal = prefs.getLong(ReadingPrefKeys.epubChapterTotal(bookPath, chapter.href), 0L)
        val pct = if (savedTotal > 0L) ReadingProgress.percent(savedChar, savedTotal) else 0
        val label = chapterTitle(chapter)
        val detail = if (savedTotal > 0L) "$label  ·  $pct%" else label
        return "${getString(R.string.epub_continue_reading)} · $detail"
    }

    private fun formatEpubChapterSubtitle(bookPath: String, chapter: EpubChapter, isLast: Boolean): String? {
        val savedChar = prefs.getLong(ReadingPrefKeys.epubChapterChar(bookPath, chapter.href), 0L)
        val savedTotal = prefs.getLong(ReadingPrefKeys.epubChapterTotal(bookPath, chapter.href), 0L)
        return buildList {
            if (isLast) add(getString(R.string.epub_last_read_badge))
            if (savedTotal > 0L) add("${ReadingProgress.percent(savedChar, savedTotal)}%")
        }.joinToString("  ·  ").ifEmpty { null }
    }

    private fun updateEpubChapterRowSubtitle(rowView: View, title: String, subtitle: String?) {
        val column = rowView as? LinearLayout ?: return
        val existing = column.getChildAt(1) as? TextView
        if (subtitle.isNullOrEmpty()) {
            if (existing != null) existing.visibility = View.GONE
            rowView.contentDescription = title
        } else {
            val subtitleView = existing ?: TextView(ui.widgetContext).apply {
                textSize = ui.tokens.dimensions.captionSp.toFloat()
                setTextColor(colors.muted)
                isDuplicateParentStateEnabled = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { tv ->
                column.addView(
                    tv,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        topMargin = ui.tokens.dimensions.spaceXs.dp()
                    },
                )
            }
            subtitleView.text = subtitle
            subtitleView.visibility = View.VISIBLE
            rowView.contentDescription = TextUtils.concat(title, "\n", subtitle)
        }
    }

    private fun refreshCachedEpubChapters(cache: CachedEpubChaptersPage, book: EpubBook) {
        val bookPath = book.file.absolutePath
        val lastHref = prefs.getString(ReadingPrefKeys.epubLastChapter(bookPath), null)
        val lastChapter = lastHref?.let { href -> book.chapters.firstOrNull { it.href == href } }
        if (lastChapter != null) {
            val label = formatEpubContinueLabel(bookPath, lastChapter)
            val button = cache.continueButton
            if (button != null) {
                button.text = label
                button.setOnClickListener { openEpubChapter(lastChapter, transition = NavTransition.PUSH) }
            } else {
                val created = ui.components.button(label, style = MiniButtonStyle.PRIMARY) {
                    openEpubChapter(lastChapter, transition = NavTransition.PUSH)
                }
                cache.body.addView(created, cache.continueInsertIndex.coerceAtMost(cache.body.childCount))
                cache.continueButton = created
            }
        } else {
            cache.continueButton?.let { cache.body.removeView(it) }
            cache.continueButton = null
        }
        cache.chapterRows.forEach { entry ->
            val isLast = lastChapter?.href == entry.chapter.href
            val subtitle = formatEpubChapterSubtitle(bookPath, entry.chapter, isLast)
            updateEpubChapterRowSubtitle(entry.rowView, chapterTitle(entry.chapter), subtitle)
        }
    }

    private fun showEpubChapters(transition: NavTransition = NavTransition.FADE) {
        val book = activeEpubBook ?: run {
            showDirectory(effectiveDirectory(), NavTransition.POP)
            return
        }
        flushProgressSave()
        clearActionProgress()
        clearActionRefs()
        activeEpubChapter = null
        activeEpubContent = null
        cachedEpubReader = null
        epubJumpChar = null
        actionTargetFolder = null
        readerScroll = null
        readerPageColumn = null
        editorMode = false
        screen = Screen.EPUB_CHAPTERS
        actionOrigin = ActionOrigin.EPUB_CHAPTERS
        immersiveReader = false
        setSystemBarsHidden(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val cached = cachedEpubChapters?.takeIf {
            it.bookFile == book.file && it.darkMode == darkMode && it.chapterCount == book.chapters.size
        }
        if (cached != null) {
            refreshCachedEpubChapters(cached, book)
            mountPage(cached.page, transition, cached.scroll)
            return
        }

        val body = ui.column()
        if (!book.author.isNullOrBlank()) {
            body.addView(ui.components.sectionHeader(book.author))
        }
        val continueInsertIndex = body.childCount
        val bookPath = book.file.absolutePath
        val lastHref = prefs.getString(ReadingPrefKeys.epubLastChapter(bookPath), null)
        val lastChapter = lastHref?.let { href -> book.chapters.firstOrNull { it.href == href } }
        var continueButton: Button? = null
        if (lastChapter != null) {
            continueButton = ui.components.button(
                formatEpubContinueLabel(bookPath, lastChapter),
                style = MiniButtonStyle.PRIMARY,
            ) {
                openEpubChapter(lastChapter, transition = NavTransition.PUSH)
            }
            body.addView(continueButton)
        }
        val chapterRows = mutableListOf<CachedEpubChapterRow>()
        if (book.chapters.isEmpty()) {
            body.addView(ui.components.status(MiniStatus.EMPTY, getString(R.string.epub_empty)))
        } else {
            book.chapters.forEach { chapter ->
                val isLast = lastChapter?.href == chapter.href
                val subtitle = formatEpubChapterSubtitle(bookPath, chapter, isLast)
                val rowView = ui.components.row(
                    title = chapterTitle(chapter),
                    subtitle = subtitle,
                    onLongClick = {
                        if (!activeExternal) {
                            showActions(ActionOrigin.EPUB_CHAPTERS, NavTransition.PUSH)
                            true
                        } else false
                    },
                ) {
                    openEpubChapter(chapter, transition = NavTransition.PUSH)
                }
                body.addView(rowView)
                chapterRows += CachedEpubChapterRow(chapter, rowView)
            }
        }
        val scaffold = ui.scrollPage(
            title = book.title,
            body = body,
            leadingAction = ui.backIconButton { navigateBack() },
            onTitleClick = { navigateBack() },
        )
        cachedEpubChapters = CachedEpubChaptersPage(
            bookFile = book.file,
            darkMode = darkMode,
            chapterCount = book.chapters.size,
            page = scaffold.page,
            scroll = scaffold.scroll,
            body = body,
            continueButton = continueButton,
            continueInsertIndex = continueInsertIndex,
            chapterRows = chapterRows,
        )
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun openEpubChapter(
        chapter: EpubChapter,
        targetChar: Long? = null,
        transition: NavTransition = NavTransition.PUSH,
    ) {
        val book = activeEpubBook ?: run {
            showDirectory(effectiveDirectory(), NavTransition.POP)
            return
        }
        flushProgressSave()
        clearActionProgress()
        clearActionRefs()
        val previousChapter = activeEpubChapter
        val previousContent = activeEpubContent
        val fontSetting = prefs.getInt("font_size", 4)
        val bookModified = book.file.lastModified()
        activeEpubChapter = chapter
        editorMode = false
        screen = Screen.READER
        val generation = ++readerGeneration
        immersiveReader = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs.edit().putString(ReadingPrefKeys.epubLastChapter(book.file.absolutePath), chapter.href).apply()

        val exactCache = if (targetChar == null) {
            cachedEpubReader?.takeIf {
                it.bookFile == book.file &&
                    it.bookModified == bookModified &&
                    it.chapterHref == chapter.href &&
                    it.darkMode == darkMode &&
                    it.fontSizeSetting == fontSetting
            }
        } else null
        if (exactCache != null) {
            exactCache.column.animate().cancel()
            exactCache.column.alpha = 1f
            activeEpubContent = exactCache.content
            readerPageColumn = exactCache.column
            readerScroll = exactCache.scroll
            loading = false
            programmaticPageChange = false
            mountPage(exactCache.page, transition, exactCache.scroll) {
                if (isDestroyed || isFinishing || generation != readerGeneration || !immersiveReader) return@mountPage
                setSystemBarsHidden(true)
            }
            return
        }

        epubJumpChar = targetChar
        loading = true
        programmaticPageChange = true
        val column = ui.column(gapDp = 0)
        column.setBackgroundColor(colors.background)
        val scroll = ui.scroll(column, fillViewport = true)
        scroll.setBackgroundColor(colors.background)
        val page = ui.readerPage(scroll)
        readerPageColumn = column
        readerScroll = scroll
        scroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (programmaticPageChange || readerScroll !== scroll || screen != Screen.READER) return@setOnScrollChangeListener
            if (scrollY != oldScrollY) epubJumpChar = null
            scheduleProgressSave()
        }
        scroll.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                flushProgressSave()
            }
            false
        }
        mountPage(page, transition, scroll) {
            if (isDestroyed || isFinishing || generation != readerGeneration || !immersiveReader) return@mountPage
            setSystemBarsHidden(true)
        }

        val reuseContent = if (previousChapter?.href == chapter.href && previousContent != null) {
            previousContent
        } else null
        val savedChar = targetChar ?: prefs.getLong(
            ReadingPrefKeys.epubChapterChar(book.file.absolutePath, chapter.href),
            0L,
        )

        val applyContent: (EpubChapterContent, Boolean) -> Unit = { content, fadeIn ->
            activeEpubContent = content
            cachedEpubReader = CachedEpubReaderPage(
                bookFile = book.file,
                bookModified = bookModified,
                chapterHref = chapter.href,
                darkMode = darkMode,
                fontSizeSetting = fontSetting,
                page = page,
                scroll = scroll,
                column = column,
                content = content,
            )
            prefs.edit()
                .putLong(ReadingPrefKeys.epubChapterTotal(book.file.absolutePath, chapter.href), content.totalCharacters)
                .apply()
            renderEpubChapterViews(
                book,
                chapter,
                content,
                scroll,
                column,
                savedChar.coerceIn(0L, content.totalCharacters),
                generation,
                fadeIn = fadeIn,
            )
        }

        if (reuseContent != null) {
            applyContent(reuseContent, false)
            return
        }

        cachedEpubReader = null
        column.addView(ui.components.status(MiniStatus.LOADING, chapterTitle(chapter)))
        val labelFallback = getString(R.string.epub_illustration)
        val labelCover = getString(R.string.epub_cover_image)
        readExecutor.execute {
            val result = runCatching {
                EpubChapterParser.parseChapter(book.file, chapter.href) { alt, isCover ->
                    when {
                        alt.isNotBlank() -> getString(R.string.epub_illustration_labeled, alt)
                        isCover -> "[$labelCover]"
                        else -> "[$labelFallback]"
                    }
                }
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration || screen != Screen.READER) return@post
                val content = result.getOrNull()
                if (content == null) {
                    loading = false
                    programmaticPageChange = false
                    val err = result.exceptionOrNull()
                    toast(
                        getString(
                            when (err) {
                                is EpubTooLargeException -> R.string.epub_too_large
                                is EpubDrmException -> R.string.epub_drm_error
                                else -> R.string.epub_parse_error
                            },
                        ),
                    )
                    showEpubChapters(NavTransition.POP)
                    return@post
                }
                applyContent(content, true)
            }
        }
    }

    private fun renderEpubChapterViews(
        book: EpubBook,
        chapter: EpubChapter,
        content: EpubChapterContent,
        scroll: ScrollView,
        column: LinearLayout,
        targetChar: Long,
        generation: Long,
        fadeIn: Boolean = false,
    ) {
        val codeBackground = ArgbEvaluator().evaluate(0.1f, colors.background, colors.outline) as Int
        val padX = if (resources.configuration.isScreenRound) 0 else 8.dp()
        column.removeAllViews()
        if (content.chunks.isEmpty()) {
            column.addView(ui.components.status(MiniStatus.EMPTY, getString(R.string.epub_empty)))
        } else {
            content.chunks.forEach { chunk ->
                val view = TextView(ui.widgetContext).apply {
                    setTextColor(colors.onBackground)
                    setTextSize(fontSizeSp())
                    setLineSpacing(2f, 1.18f)
                    setPadding(padX, 6.dp(), padX, 8.dp())
                    setTextIsSelectable(true)
                    setTypeface(Typeface.create("sans", Typeface.NORMAL))
                    setLinkTextColor(colors.accent)
                    movementMethod = LinkMovementMethod.getInstance()
                    text = EpubRenderer.render(
                        context = ui.widgetContext,
                        chunk = chunk,
                        accentColor = colors.accent,
                        codeBackground = codeBackground,
                        onImageClick = { zipPath -> openEpubImage(book.file, zipPath) },
                        onInternalLinkClick = { href -> openEpubInternalLink(book, href) },
                    )
                }
                column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val footer = buildEpubFooter(book, chapter)
        if (footer != null) column.addView(footer)

        if (fadeIn && MiniTransitions.isEnabled(this) && ui.tokens.motion.stateFadeMs > 0) {
            column.alpha = 0f
            column.animate()
                .alpha(1f)
                .setDuration(ui.tokens.motion.stateFadeMs.toLong())
                .setInterpolator(MiniTransitions.interpolator(ui.tokens.motion.standardEasing))
                .start()
        } else {
            column.alpha = 1f
        }

        scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                if (isDestroyed || generation != readerGeneration || readerScroll !== scroll) return true
                val y = when {
                    content.chunks.isEmpty() || targetChar <= 0L -> 0
                    targetChar >= content.totalCharacters -> (column.height - scroll.height).coerceAtLeast(0)
                    else -> {
                        val chunkIdx = content.chunkIndexForCharacter(targetChar)
                        val chunk = content.chunks[chunkIdx]
                        val tv = column.getChildAt(chunkIdx) as? TextView
                        val layout = tv?.layout
                        if (tv != null && layout != null) {
                            val localChars = (targetChar - chunk.startChar).coerceIn(0L, chunk.charCount)
                            val utf16 = utf16OffsetForCodePoints(chunk.text, localChars)
                            val line = layout.getLineForOffset(chunk.text.codePointBoundary(utf16))
                            (tv.top + tv.totalPaddingTop + layout.getLineTop(line)).coerceAtLeast(0)
                        } else 0
                    }
                }
                scroll.scrollTo(0, y)
                epubJumpChar = if (targetChar > 0L) targetChar else null
                loading = false
                programmaticPageChange = false
                flushProgressSave()
                return true
            }
        })
    }

    private fun buildEpubFooter(book: EpubBook, chapter: EpubChapter): View? {
        val hasPrev = chapter.index > 0
        val hasNext = chapter.index < book.chapters.lastIndex
        if (!hasPrev && !hasNext) return null
        val d = ui.tokens.dimensions
        val inset = if (resources.configuration.isScreenRound) 0 else d.spaceSm.dp()
        return ui.column(d.spaceXs).apply {
            setPadding(inset, d.spaceMd.dp(), inset, d.spaceMd.dp())
            if (hasNext) {
                addView(ui.components.button(getString(R.string.epub_next_chapter), MiniButtonStyle.SECONDARY) {
                    openEpubChapter(book.chapters[chapter.index + 1], transition = NavTransition.PUSH)
                })
            }
            if (hasPrev) {
                addView(ui.components.button(getString(R.string.epub_prev_chapter), MiniButtonStyle.SECONDARY) {
                    openEpubChapter(book.chapters[chapter.index - 1], transition = NavTransition.POP)
                })
            }
        }
    }

    private fun openEpubImage(epubFile: File, zipPath: String) {
        // Persist reading progress before handing focus to an external image viewer.
        flushProgressSave()
        val generation = readerGeneration
        readExecutor.execute {
            val extracted = runCatching {
                EpubZip.extractImage(epubFile, zipPath, EpubImageProvider.imageCacheDir(this))
            }
            mainHandler.post {
                if (isDestroyed || isFinishing || generation != readerGeneration) return@post
                val imageFile = extracted.getOrNull()
                if (imageFile == null) {
                    toast(getString(if (extracted.isFailure) R.string.epub_image_open_error else R.string.epub_image_not_found))
                    return@post
                }
                val uri = EpubImageProvider.uriFor(this, imageFile)
                val mime = EpubImageProvider.mimeTypeFor(imageFile.name)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    toast(getString(R.string.epub_image_open_error))
                }
            }
        }
    }

    private fun openEpubInternalLink(book: EpubBook, targetHref: String) {
        flushProgressSave()
        val target = book.chapters.firstOrNull { it.href == targetHref }
            ?: book.chapters.firstOrNull { it.href.equals(targetHref, ignoreCase = true) }
        if (target == null) {
            toast(getString(R.string.epub_chapter_not_found))
            return
        }
        openEpubChapter(target, transition = NavTransition.PUSH)
    }

    private fun captureEpubCharOffset(): Long {
        val content = activeEpubContent ?: return epubJumpChar ?: 0L
        if (content.chunks.isEmpty()) return 0L
        val scroll = readerScroll ?: return epubJumpChar ?: 0L
        val column = readerPageColumn ?: return epubJumpChar ?: 0L
        epubJumpChar?.let { return it.coerceIn(0L, content.totalCharacters) }
        if (scroll.scrollY > 0 && !scroll.canScrollVertically(1)) return content.totalCharacters
        val chunkIdx = content.chunks.indices.firstOrNull { i ->
            val child = column.getChildAt(i)
            child != null && child.bottom > scroll.scrollY + 4.dp()
        } ?: content.chunks.lastIndex
        val chunk = content.chunks[chunkIdx]
        val view = column.getChildAt(chunkIdx) as? TextView ?: return chunk.startChar
        val layout = view.layout ?: return chunk.startChar
        val y = (scroll.scrollY - view.top - view.totalPaddingTop).coerceAtLeast(0)
        val line = layout.getLineForVertical(y)
        val utf16 = layout.getLineStart(line).coerceIn(0, chunk.text.length)
        val localChars = chunk.text.codePointCount(0, chunk.text.codePointBoundary(utf16)).toLong()
        return (chunk.startChar + localChars).coerceIn(0L, content.totalCharacters)
    }

    private fun utf16OffsetForCodePoints(text: String, codePoints: Long): Int {
        if (codePoints <= 0L) return 0
        var remaining = codePoints
        var offset = 0
        while (remaining > 0L && offset < text.length) {
            offset += Character.charCount(text.codePointAt(offset))
            remaining--
        }
        return offset
    }

    private fun chapterTitle(chapter: EpubChapter): String =
        chapter.title.ifBlank { getString(R.string.epub_chapter_fallback, chapter.index + 1) }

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

    private fun currentVersionLabel(): String = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        getString(R.string.about_version_code, info.versionName.orEmpty(), code)
    }.getOrDefault(getString(R.string.current_version, currentVersionName()))

    private fun openReleasesPage() {
        val url = getString(R.string.updates_url)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            showNoBrowserDialog(url)
        } catch (_: SecurityException) {
            showNoBrowserDialog(url)
        }
    }

    private fun showNoBrowserDialog(url: String) {
        val dialog = ui.components.dialog(
            title = getString(R.string.check_updates),
            message = getString(R.string.updates_no_handler, url),
            actions = listOf(
                MiniAction(getString(R.string.copy_address), MiniButtonStyle.PRIMARY) {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.check_updates), url))
                    toast(getString(R.string.copied))
                },
                MiniAction(getString(R.string.close), MiniButtonStyle.SECONDARY) {},
            ),
            style = MiniConfirmStyle.CARD,
        )
        showTrackedDialog(dialog)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (themeMode == MiniThemeMode.SYSTEM) {
            val resolvedDark = MiniThemeHelper.resolveDark(MiniThemeMode.SYSTEM, newConfig)
            if (resolvedDark != darkMode) {
                applyResolvedTheme(resolvedDark)
            }
        }
    }

    private fun loadThemeMode(): MiniThemeMode {
        prefs.getString(themeModePrefKey, null)?.let { return MiniThemeMode.fromPref(it) }
        return if (prefs.getBoolean("dark_mode", true)) MiniThemeMode.DARK else MiniThemeMode.LIGHT
    }

    private fun setThemeMode(mode: MiniThemeMode) {
        if (themeMode == mode) return
        themeMode = mode
        val resolvedDark = MiniThemeHelper.resolveDark(mode, resources.configuration)
        prefs.edit()
            .putString(themeModePrefKey, mode.prefValue)
            .putBoolean("dark_mode", resolvedDark)
            .apply()
        if (resolvedDark != darkMode) {
            applyResolvedTheme(resolvedDark)
        }
    }

    private fun applyResolvedTheme(value: Boolean) {
        val settingsScrollY = if (screen == Screen.SETTINGS || screen == Screen.SETTINGS_APPEARANCE) activeScrollView?.scrollY ?: 0 else 0
        if (editorMode) {
            editor?.let {
                editorDraft = it.text?.toString().orEmpty()
                editorCursor = it.selectionStart.coerceAtLeast(0)
            }
            editorSavedScrollY = editorScroll?.scrollY ?: 0
            editor = null
            editorScroll = null
            editorPage = null
        }
        clearAllPageCaches()
        darkMode = value
        prefs.edit().putBoolean("dark_mode", value).apply()
        ui = MiniReadUi(this, value)
        root.tokens = ui.tokens
        root.setBackgroundColor(Color.TRANSPARENT)
        applySystemTheme()
        when (screen) {
            Screen.DIRECTORY -> showDirectory(effectiveDirectory(), NavTransition.NONE)
            Screen.SETTINGS -> showSettings(settingsScrollY, NavTransition.NONE)
            Screen.SETTINGS_APPEARANCE -> showAppearanceSettings(settingsScrollY, NavTransition.NONE)
            Screen.SETTINGS_CROWN -> showCrownSettings(NavTransition.NONE)
            Screen.SETTINGS_LANGUAGE -> showLanguageSettings(NavTransition.NONE)
            Screen.SETTINGS_LIBRARY -> showLibrarySettings(NavTransition.NONE)
            Screen.ABOUT -> showAboutPage(NavTransition.NONE)
            Screen.EPUB_CHAPTERS -> showEpubChapters(NavTransition.NONE)
            Screen.READER -> {
                val chapter = activeEpubChapter
                if (chapter != null && activeEpubBook != null) {
                    openEpubChapter(chapter, targetChar = captureEpubCharOffset(), transition = NavTransition.NONE)
                } else {
                    showReader(transition = NavTransition.NONE)
                }
            }
            Screen.ACTIONS -> {
                val folder = actionTargetFolder
                if (folder != null) {
                    showFolderActions(folder, NavTransition.NONE)
                } else {
                    showActions(actionOrigin, NavTransition.NONE)
                }
            }
        }
    }

    private fun showReader(
        jump: ProgressJump? = null,
        resume: Boolean = true,
        editorJump: EditorJump? = null,
        transition: NavTransition = NavTransition.PUSH,
    ) {
        clearActionProgress()
        clearActionRefs()
        activeEpubChapter = null
        activeEpubContent = null
        activeEpubBook = null
        cachedEpubChapters = null
        cachedEpubReader = null
        actionTargetFolder = null
        val fontSetting = prefs.getInt("font_size", 4)
        if (editorMode) {
            val existingPage = editorPage
            val existingScroll = editorScroll
            val existingEditor = editor
            if (existingPage != null && existingScroll != null && existingEditor != null &&
                editorDarkMode == darkMode && editorFontSizeSetting == fontSetting
            ) {
                remountEditor(existingPage, existingScroll, existingEditor, editorJump, transition)
            } else {
                showEditor(editorDraft, editorJump?.offset ?: editorCursor, editorSavedScrollY, editorJump, transition)
            }
            return
        }
        val file = activeFile
        if (file == null || activeReader == null) {
            showDirectory(effectiveDirectory(), NavTransition.POP)
            return
        }
        screen = Screen.READER
        val generation = ++readerGeneration
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val fileModified = file.lastModified()
        val fileLength = file.length()
        val exactCache = if (jump == null && resume && loadedPages.isNotEmpty()) {
            cachedTextReader?.takeIf {
                it.file == file &&
                    it.fileModified == fileModified &&
                    it.fileLength == fileLength &&
                    it.darkMode == darkMode &&
                    it.fontSizeSetting == fontSetting
            }
        } else null
        if (exactCache != null) {
            exactCache.column.animate().cancel()
            exactCache.column.alpha = 1f
            readerPageColumn = exactCache.column
            readerScroll = exactCache.scroll
            mountPage(exactCache.page, transition, exactCache.scroll) {
                if (isDestroyed || isFinishing || generation != readerGeneration || !immersiveReader) return@mountPage
                setSystemBarsHidden(true)
            }
            return
        }

        val column = ui.column(gapDp = 0)
        column.setBackgroundColor(colors.background)
        val scroll = ui.scroll(column, fillViewport = true)
        scroll.setBackgroundColor(colors.background)
        val page = ui.readerPage(scroll)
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
        cachedTextReader = CachedTextReaderPage(
            file = file,
            fileModified = fileModified,
            fileLength = fileLength,
            darkMode = darkMode,
            fontSizeSetting = fontSetting,
            page = page,
            scroll = scroll,
            column = column,
        )
        mountPage(page, transition, scroll) {
            if (isDestroyed || isFinishing || generation != readerGeneration || !immersiveReader) return@mountPage
            setSystemBarsHidden(true)
        }
        loadInitialReaderWindow(currentPageStart, jump, resume)
    }

    private fun findHeaderTitleView(header: View?): TextView? {
        val group = header as? ViewGroup ?: return null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is TextView) return child
        }
        return null
    }

    private fun showFolderActions(folder: File, transition: NavTransition = NavTransition.PUSH) {
        clearActionProgress()
        clearActionRefs()
        actionTargetFolder = folder
        actionOrigin = ActionOrigin.DIRECTORY
        activeFile = null
        activeEpubBook = null
        activeEpubChapter = null
        activeEpubContent = null
        screen = Screen.ACTIONS
        immersiveReader = false
        setSystemBarsHidden(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val body = ui.column()
        val pinLabel = getString(if (isPinned(folder)) R.string.unpin else R.string.pin_to_top)
        body.addView(ui.components.button(pinLabel, MiniButtonStyle.SECONDARY) { togglePin(folder) })
        val title = if (isSameDir(folder, bookshelfDirectory)) getString(R.string.bookshelf) else folder.name
        val scaffold = ui.scrollPage(
            title = title,
            body = body,
            leadingAction = ui.backIconButton { navigateBack() },
            onTitleClick = { navigateBack() },
        )
        actionHeaderTitle = findHeaderTitleView(scaffold.header)
        mountPage(scaffold.page, transition, scaffold.scroll)
    }

    private fun showActions(origin: ActionOrigin? = null, transition: NavTransition = NavTransition.PUSH) {
        clearActionProgress()
        clearActionRefs()
        actionTargetFolder = null
        val fromReader = screen == Screen.READER && !editorMode && origin != ActionOrigin.DIRECTORY && origin != ActionOrigin.EPUB_CHAPTERS
        val fromEditor = screen == Screen.READER && editorMode && origin != ActionOrigin.DIRECTORY && origin != ActionOrigin.EPUB_CHAPTERS
        if (fromReader) flushProgressSave()
        val isEpub = activeFile?.let { DocumentFiles.isEpubName(it.name) } == true || activeEpubBook != null
        val epubCharSnapshot = if (fromReader && isEpubReader) captureEpubCharOffset() else null
        val anchor = if (fromReader && !isEpubReader) captureReaderAnchor() else null
        var editorAnchor: EditorAnchor? = null
        if (origin != null) {
            actionOrigin = origin
        } else if (screen != Screen.ACTIONS) {
            actionOrigin = when {
                editorMode -> ActionOrigin.EDITOR
                screen == Screen.EPUB_CHAPTERS -> ActionOrigin.EPUB_CHAPTERS
                else -> ActionOrigin.READER
            }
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
        val epubBook = activeEpubBook
        val epubChapter = activeEpubChapter
        val progressSlot = FrameLayout(ui.widgetContext).apply { visibility = View.GONE }
        actionProgressSlot = progressSlot
        val showProgressSlot = file != null && (
            (isEpub && epubChapter != null && actionOrigin == ActionOrigin.READER) ||
                (!activeExternal && (actionOrigin == ActionOrigin.READER || actionOrigin == ActionOrigin.EDITOR))
            )
        if (showProgressSlot) {
            body.addView(progressSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (isEpub && epubBook != null && epubChapter != null && actionOrigin == ActionOrigin.READER) {
            if (epubChapter.index < epubBook.chapters.lastIndex) {
                body.addView(components.button(getString(R.string.epub_next_chapter), MiniButtonStyle.SECONDARY) {
                    openEpubChapter(epubBook.chapters[epubChapter.index + 1], transition = NavTransition.PUSH)
                })
            }
            if (epubChapter.index > 0) {
                body.addView(components.button(getString(R.string.epub_prev_chapter), MiniButtonStyle.SECONDARY) {
                    openEpubChapter(epubBook.chapters[epubChapter.index - 1], transition = NavTransition.POP)
                })
            }
        }
        if (activeExternal) {
            body.addView(components.button(getString(R.string.import_to_notes)) { importExternalToLibrary() })
            val source = externalSource
            if (source != null) {
                val cap = ExternalUriSupport.evaluateDeleteCapability(this, source, privateAppDirs())
                val canDelete = cap == ExternalDeleteCapability.SAF_DELETE ||
                    cap == ExternalDeleteCapability.MEDIA_STORE ||
                    cap == ExternalDeleteCapability.DIRECT_FILE
                body.addView(components.button(getString(R.string.delete_original), MiniButtonStyle.DANGER) {
                    confirmDeleteExternalSource(source)
                }.apply { isEnabled = canDelete })
                if (!canDelete) {
                    body.addView(TextView(ui.widgetContext).apply {
                        text = getString(R.string.delete_original_readonly)
                        textSize = ui.tokens.dimensions.captionSp.toFloat()
                        setTextColor(colors.muted)
                        setPaddingRelative(ui.tokens.dimensions.spaceMd.dp(), 0, ui.tokens.dimensions.spaceMd.dp(), 0)
                    })
                }
            }
        } else if (editorMode) {
            body.addView(components.button(getString(R.string.exit_edit)) { finishEditing() })
            body.addView(components.button(getString(R.string.insert_newline), MiniButtonStyle.SECONDARY) { insertNewline() })
        } else if (file != null) {
            val pinLabel = getString(if (isPinned(file)) R.string.unpin else R.string.pin_to_top)
            actionPinButton = components.button(pinLabel, MiniButtonStyle.SECONDARY) { togglePin(activeFile ?: file) }.also {
                body.addView(it)
            }
            val inShelf = isInBookshelf(file)
            val shelfLabel = getString(if (inShelf) R.string.remove_from_bookshelf else R.string.add_to_bookshelf)
            actionBookshelfButton = components.button(shelfLabel, MiniButtonStyle.SECONDARY) {
                toggleBookshelf(activeFile ?: file)
            }.also { body.addView(it) }
            body.addView(components.button(getString(R.string.rename), MiniButtonStyle.SECONDARY) { showRenameDialog() })
            if (!isEpub) {
                body.addView(components.button(getString(R.string.edit)) { beginEditing() })
            }
            body.addView(components.button(getString(R.string.delete), MiniButtonStyle.DANGER) { confirmDelete() })
        }
        val title = when {
            isEpub && epubBook != null && epubChapter != null && actionOrigin == ActionOrigin.READER -> chapterTitle(epubChapter)
            isEpub && epubBook != null -> epubBook.title
            file != null -> displayTitle(file)
            else -> externalName
        }
        val scaffold = ui.scrollPage(
            title = title,
            body = body,
            leadingAction = ui.backIconButton { navigateBack() },
            onTitleClick = { navigateBack() },
        )
        actionHeaderTitle = findHeaderTitleView(scaffold.header)
        if (file != null && progressSlot.parent === body && isEpub && epubChapter != null && actionOrigin == ActionOrigin.READER) {
            val content = activeEpubContent
            val total = content?.totalCharacters ?: prefs.getLong(
                ReadingPrefKeys.epubChapterTotal(file.absolutePath, epubChapter.href),
                0L,
            )
            if (total > 0L) {
                val pos = (epubCharSnapshot ?: prefs.getLong(
                    ReadingPrefKeys.epubChapterChar(file.absolutePath, epubChapter.href),
                    0L,
                )).coerceIn(0L, total)
                mountActionProgress(ProgressSource.EpubChapter(total), pos, progressSlot, animate = false)
            }
        }
        mountPage(scaffold.page, transition, scaffold.scroll)
        if (file != null && progressSlot.parent === body) {
            when {
                isEpub && epubChapter != null && actionOrigin == ActionOrigin.READER -> Unit
                actionOrigin == ActionOrigin.EDITOR -> {
                    prepareEditorActionProgress(editorDraft, editorAnchor, progressSlot)
                }
                else -> {
                    prepareActionProgress(file, anchor, progressSlot)
                }
            }
        }
    }

    private fun isPinned(file: File): Boolean =
        prefs.getLong(ReadingPrefKeys.pinnedAt(file.absolutePath), 0L) > 0L

    private fun togglePin(file: File) {
        val key = ReadingPrefKeys.pinnedAt(file.absolutePath)
        val nowPinned = !isPinned(file)
        if (!nowPinned) {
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
        if (actionOrigin == ActionOrigin.DIRECTORY) {
            showDirectory(effectiveDirectory(), NavTransition.POP)
        } else {
            actionPinButton?.text = getString(if (nowPinned) R.string.unpin else R.string.pin_to_top)
        }
    }

    private fun toggleBookshelf(file: File) {
        if (fileOperationRunning) return
        val movingOut = isInBookshelf(file)
        val targetDir = if (movingOut) rootDirectory else bookshelfDirectory
        fileOperationRunning = true
        val generation = readerGeneration
        MiniReadExecutors.submitWrite {
            val outcome = runCatching { DocumentFiles.moveFileToDirectory(file, targetDir) }
            mainHandler.post {
                fileOperationRunning = false
                if (isDestroyed || isFinishing) return@post
                val target = outcome.getOrNull()
                if (target == null) {
                    toast(getString(R.string.storage_error))
                    return@post
                }
                migrateProgressPrefs(file, target)
                characterIndex = null
                if (generation == readerGeneration) {
                    activeFile = target
                    if (DocumentFiles.isEpubName(target.name)) {
                        activeEpubBook = activeEpubBook?.copy(file = target)
                        cachedEpubChapters?.bookFile = target
                        cachedEpubReader?.let {
                            it.bookFile = target
                            it.bookModified = target.lastModified()
                        }
                        epubReturnDirectory = if (movingOut) rootDirectory else bookshelfDirectory
                    } else {
                        activeReader = FilePageReader(target)
                        cachedTextReader?.let {
                            it.file = target
                            it.fileModified = target.lastModified()
                            it.fileLength = target.length()
                        } ?: run {
                            currentPageStart = prefs.getLong(progressKey(target), 0L).coerceIn(0L, target.length())
                            currentPageNext = currentPageStart
                            pageStarts.clear()
                        }
                    }
                    toast(getString(if (movingOut) R.string.removed_from_bookshelf else R.string.moved_to_bookshelf))
                    if (actionOrigin == ActionOrigin.DIRECTORY) {
                        showDirectory(effectiveDirectory(), NavTransition.POP)
                    } else {
                        actionBookshelfButton?.text = getString(
                            if (isInBookshelf(target)) R.string.remove_from_bookshelf else R.string.add_to_bookshelf,
                        )
                    }
                }
            }
        }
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
        actionProgressSlot?.animate()?.cancel()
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
        progressTask = readExecutor.submit {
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
                mountActionProgress(ProgressSource.Reader(index), position, slot, animate = true)
            }
        }
    }

    private fun prepareEditorActionProgress(draft: String, anchor: EditorAnchor?, slot: FrameLayout) {
        val generation = readerGeneration
        val snapshot = anchor ?: EditorAnchor(editorCursor.coerceIn(0, draft.length), false)
        progressTask = readExecutor.submit {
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
                mountActionProgress(ProgressSource.Editor(index), position, slot, animate = true)
            }
        }
    }

    private fun mountActionProgress(source: ProgressSource, position: Long, slot: FrameLayout, animate: Boolean = false) {
        val body = ui.column(gapDp = 0).apply {
            val d = ui.tokens.dimensions
            val inset = if (resources.configuration.isScreenRound) 0 else d.spaceMd.dp()
            setPaddingRelative(inset, d.spaceXs.dp(), inset, d.spaceSm.dp())
        }
        val title = TextView(ui.widgetContext).apply {
            text = getString(R.string.reading_progress)
            textSize = ui.tokens.dimensions.bodySp.toFloat()
            setTextColor(colors.onBackground)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        val value = TextView(ui.widgetContext).apply {
            textSize = ui.tokens.dimensions.captionSp.toFloat()
            setTextColor(colors.accent)
            fontFeatureSettings = "tnum"
        }
        body.addView(title)
        body.addView(value)
        slot.addView(body)
        val progress = ActionProgress(source, value, position)
        actionProgress = progress
        renderActionProgress(progress)
        slot.animate().cancel()
        if (animate && MiniTransitions.isEnabled(this) && ui.tokens.motion.stateFadeMs > 0) {
            slot.alpha = 0f
            slot.visibility = View.VISIBLE
            slot.animate()
                .alpha(1f)
                .setDuration(ui.tokens.motion.stateFadeMs.toLong())
                .setInterpolator(MiniTransitions.interpolator(ui.tokens.motion.standardEasing))
                .start()
        } else {
            slot.alpha = 1f
            slot.visibility = View.VISIBLE
        }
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
        if (DocumentFiles.isEpubName(file.name) || fileOperationRunning) return
        fileOperationRunning = true
        val generation = readerGeneration
        readExecutor.execute {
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

    private fun remountEditor(
        page: View,
        scroll: ScrollView,
        field: EditText,
        jump: EditorJump? = null,
        transition: NavTransition = NavTransition.POP,
    ) {
        clearActionProgress()
        clearActionRefs()
        screen = Screen.READER
        val generation = ++readerGeneration
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        editorPage = page
        editorScroll = scroll
        editor = field
        mountPage(page, transition, scroll) {
            if (isDestroyed || isFinishing || generation != readerGeneration || !editorMode || editor !== field) return@mountPage
            if (immersiveReader) setSystemBarsHidden(true)
            field.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
        if (jump != null) {
            applyEditorJump(scroll, field, jump, generation)
        } else {
            field.requestFocus()
            field.setSelection(editorCursor.coerceIn(0, field.length()))
            scroll.post {
                if (editorScroll === scroll) scroll.scrollTo(0, editorSavedScrollY)
            }
        }
    }

    private fun showEditor(
        content: String,
        cursorPosition: Int = content.length,
        scrollY: Int = 0,
        jump: EditorJump? = null,
        transition: NavTransition = NavTransition.PUSH,
    ) {
        clearActionProgress()
        clearActionRefs()
        screen = Screen.READER
        val generation = ++readerGeneration
        loading = false
        programmaticPageChange = false
        immersiveReader = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        editorDraft = content
        editorCursor = cursorPosition.coerceIn(0, content.length)
        editorSavedScrollY = scrollY
        val fontSetting = prefs.getInt("font_size", 4)
        val padX = if (resources.configuration.isScreenRound) 0 else 8.dp()
        val field = EditText(ui.widgetContext).apply {
            setText(content)
            setTextColor(colors.onBackground)
            setHintTextColor(colors.muted)
            textSize = fontSizeSp(fontSetting)
            setLineSpacing(2f, 1.15f)
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            showSoftInputOnFocus = true
            setPadding(padX, 6.dp(), padX, 8.dp())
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
        val scroll = ui.scroll(field, fillViewport = true)
        scroll.setBackgroundColor(colors.background)
        val page = ui.readerPage(scroll)
        editorScroll = scroll
        editorPage = page
        editorDarkMode = darkMode
        editorFontSizeSetting = fontSetting
        mountPage(page, transition, scroll) {
            if (isDestroyed || isFinishing || generation != readerGeneration || !editorMode || editor !== field) return@mountPage
            if (immersiveReader) setSystemBarsHidden(true)
            field.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
        if (jump != null) {
            applyEditorJump(scroll, field, jump, generation)
        } else {
            field.requestFocus()
            field.setSelection(editorCursor.coerceIn(0, field.length()))
            if (scrollY > 0) scroll.post { if (editorScroll === scroll) scroll.scrollTo(0, scrollY) }
        }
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
        MiniReadExecutors.submitWrite {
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
                editorPage = null
                cachedTextReader = null
                editorDraft = ""
                editorCursor = 0
                editorSavedScrollY = 0
                characterIndex = null
                clearProgressPrefs(file)
                recordLastOpened(file)
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
                if (returnToDirectory) {
                    activeFile = null
                    showDirectory(effectiveDirectory(), NavTransition.POP)
                } else {
                    activeReader = FilePageReader(file)
                    currentPageStart = 0L
                    currentPageNext = 0L
                    pageStarts.clear()
                    showReader(resume = false, transition = NavTransition.POP)
                }
            }
        }
    }

    private fun insertNewline() {
        val target = editor
        val scroll = editorScroll
        val page = editorPage
        val fontSetting = prefs.getInt("font_size", 4)
        if (target != null && scroll != null && page != null &&
            editorDarkMode == darkMode && editorFontSizeSetting == fontSetting
        ) {
            val start = editorCursor.coerceIn(0, target.length())
            target.text?.insert(start, "\n")
            editorCursor = (start + 1).coerceAtMost(target.length())
            remountEditor(page, scroll, target, transition = NavTransition.POP)
            return
        }
        val start = editorCursor.coerceIn(0, editorDraft.length)
        editorDraft = editorDraft.substring(0, start) + "\n" + editorDraft.substring(start)
        editorCursor = (start + 1).coerceAtMost(editorDraft.length)
        showEditor(editorDraft, editorCursor, editorSavedScrollY, transition = NavTransition.POP)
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
        readExecutor.execute {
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
                if (MiniTransitions.isEnabled(this) && ui.tokens.motion.stateFadeMs > 0) {
                    column.alpha = 0f
                    column.animate()
                        .alpha(1f)
                        .setDuration(ui.tokens.motion.stateFadeMs.toLong())
                        .setInterpolator(MiniTransitions.interpolator(ui.tokens.motion.standardEasing))
                        .start()
                } else {
                    column.alpha = 1f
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
        val padX = if (resources.configuration.isScreenRound) 0 else 8.dp()
        return TextView(ui.widgetContext).apply {
            setTextColor(colors.onBackground)
            textSize = fontSizeSp()
            setLineSpacing(2f, 1.18f)
            setPadding(padX, 6.dp(), padX, 8.dp())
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
        readExecutor.execute {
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
                val observer = scroll.viewTreeObserver
                observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        val live = scroll.viewTreeObserver
                        if (live.isAlive) live.removeOnPreDrawListener(this)
                        else if (observer.isAlive) observer.removeOnPreDrawListener(this)
                        if (isDestroyed || generation != readerGeneration || readerScroll !== scroll) return true
                        if (loadedPages.size > maxLoadedTextPages && column.childCount > 1) {
                            val evictedHeight = column.getChildAt(0).height
                            column.removeViewAt(0)
                            loadedPages.removeAt(0)
                            if (evictedHeight > 0) scroll.scrollBy(0, -evictedHeight)
                        }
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
        readExecutor.execute {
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
                if (loadedPages.size > maxLoadedTextPages && column.childCount > 1) {
                    val lastIdx = column.childCount - 1
                    column.removeViewAt(lastIdx)
                    loadedPages.removeAt(loadedPages.lastIndex)
                }
                val observer = scroll.viewTreeObserver
                observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        val live = scroll.viewTreeObserver
                        if (live.isAlive) live.removeOnPreDrawListener(this)
                        else if (observer.isAlive) observer.removeOnPreDrawListener(this)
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
        if (screen != Screen.READER || editorMode || programmaticPageChange) return
        if (isEpubReader) {
            val chapter = activeEpubChapter ?: return
            val content = activeEpubContent ?: return
            val charOffset = captureEpubCharOffset()
            prefs.edit()
                .putString(ReadingPrefKeys.epubLastChapter(file.absolutePath), chapter.href)
                .putLong(ReadingPrefKeys.epubChapterChar(file.absolutePath, chapter.href), charOffset)
                .putLong(ReadingPrefKeys.epubChapterTotal(file.absolutePath, chapter.href), content.totalCharacters)
                .apply()
            return
        }
        if (loadedPages.isEmpty()) return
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

    private fun clearProgressPrefs(file: File) {
        prefs.edit().apply {
            ReadingPrefKeys.allFor(file.absolutePath).forEach(::remove)
        }.apply()
    }

    private fun clearDocumentPrefs(file: File) {
        val allKeys = prefs.all.keys
        prefs.edit().apply {
            ReadingPrefKeys.keysForRemoval(file.absolutePath, allKeys).forEach(::remove)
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
            existingKeys = all.keys,
        )
        editor.apply()
    }

    private fun showRenameDialog() {
        val file = activeFile ?: return
        val ext = file.extension.ifEmpty { "txt" }
        val parentDir = file.parentFile ?: effectiveDirectory()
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
            MiniReadExecutors.submitWrite {
                val outcome = runCatching {
                    val target = DocumentFiles.uniqueFile(parentDir, desiredName)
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
                        activeFile = target
                        val isEpub = DocumentFiles.isEpubName(target.name)
                        if (isEpub) {
                            activeEpubBook = activeEpubBook?.copy(file = target)
                            cachedEpubChapters?.bookFile = target
                            cachedEpubReader?.let {
                                it.bookFile = target
                                it.bookModified = target.lastModified()
                            }
                        } else {
                            activeReader = FilePageReader(target)
                            cachedTextReader?.let {
                                it.file = target
                                it.fileModified = target.lastModified()
                                it.fileLength = target.length()
                            } ?: run {
                                currentPageStart = prefs.getLong(progressKey(target), 0L).coerceIn(0L, target.length())
                                currentPageNext = currentPageStart
                                pageStarts.clear()
                            }
                        }
                        done(true)
                        if (!isEpub || (activeEpubBook == null && actionOrigin != ActionOrigin.READER)) {
                            actionHeaderTitle?.text = displayTitle(target)
                        }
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
            MiniReadExecutors.submitWrite {
                val deleted = runCatching { file.delete() }.getOrDefault(false)
                val stillExists = file.exists()
                mainHandler.post {
                    fileOperationRunning = false
                    if (isDestroyed || isFinishing) return@post
                    if (!deleted && stillExists) {
                        toast(getString(R.string.storage_error))
                    } else {
                        clearDocumentPrefs(file)
                        clearReaderAndBookCaches()
                        characterIndex = null
                        activeReader = null
                        activeFile = null
                        activeEpubBook = null
                        activeEpubChapter = null
                        activeEpubContent = null
                        showDirectory(effectiveDirectory(), NavTransition.POP)
                    }
                }
            }
        }
        showTrackedDialog(dialog)
    }

    private fun showTrackedDialog(dialog: Dialog) {
        ui.attachSwipe(dialog)
        dialogHost.show(dialog)
    }

    private fun dismissActiveDialog() {
        dialogHost.dismiss()
    }

    @Suppress("DEPRECATION")
    private fun launchImporter() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/epub+zip", "application/octet-stream"),
            )
        }
        startActivityForResult(intent, importRequestCode)
    }

    @Suppress("DEPRECATION")
    private fun launchFolderImporter() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, folderImportRequestCode)
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.link_open_error))
        }
    }

    private fun importTreeToLibrary(treeUri: Uri) {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val targetRoot = rootDirectory
        MiniReadExecutors.submitWrite {
            var count = 0
            runCatching {
                val proj = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                )
                contentResolver.query(childrenUri, proj, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val childId = cursor.getString(0) ?: continue
                        val rawName = cursor.getString(1) ?: continue
                        val mime = cursor.getString(2)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        val safeName = DocumentFiles.sanitizeFileName(rawName, "")
                        if (!DocumentFiles.isSupportedDocumentName(safeName)) continue
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val target = DocumentFiles.createUniqueFile(targetRoot, safeName)
                        if (copyUriToFile(childUri, target)) count++ else target.delete()
                    }
                }
            }
            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                toast(
                    if (count > 0) getString(R.string.folder_import_done, count)
                    else getString(R.string.folder_import_none),
                )
                showDirectory(rootDirectory, NavTransition.POP)
            }
        }
    }

    private fun showNewDocumentDialog() {
        val dialog = ui.newDocumentTypeDialog { extension ->
            createNewDocument(extension)
        }
        showTrackedDialog(dialog)
    }

    private fun createNewDocument(extension: String) {
        if (fileOperationRunning) return
        fileOperationRunning = true
        val safeExt = if (extension == "md") "md" else "txt"
        val baseNameRes = if (safeExt == "md") R.string.new_markdown_default_name else R.string.new_document_default_name
        val defaultName = getString(baseNameRes) + ".$safeExt"
        MiniReadExecutors.submitWrite {
            val result = runCatching {
                DocumentFiles.createUniqueFile(rootDirectory, defaultName)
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
                currentDirectory = rootDirectory
                activeFile = file
                activeReader = FilePageReader(file)
                recordLastOpened(file)
                currentPageStart = 0L
                pageStarts.clear()
                characterIndex = null
                editorMode = true
                editor = null
                editorScroll = null
                editorPage = null
                editorSavedScrollY = 0
                showEditor("", transition = NavTransition.PUSH)
            }
        }
    }

    private fun copyUriToFile(uri: Uri, target: File): Boolean {
        val temp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.part")
        return try {
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, 32 * 1024)
                    output.flush()
                    output.fd.sync()
                }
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
        MiniReadExecutors.submitWrite {
            val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
            val rawName = queryDisplayName(uri)
            val fallback = if (isEpubMimeType(mime)) "book.epub" else "document.txt"
            val name = DocumentFiles.sanitizeFileName(rawName, fallback)
            if (!DocumentFiles.isSupportedDocumentName(name)) {
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    toast(getString(R.string.file_type_error))
                    showLibrarySettings(transition = NavTransition.NONE)
                }
                return@submitWrite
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
                showDirectory(rootDirectory, NavTransition.POP)
            }
        }
    }

    private fun openExternalDocument(uri: Uri) {
        clearActionProgress()
        clearActionRefs()
        clearReaderAndBookCaches()
        editorMode = false
        editor = null
        editorScroll = null
        editorPage = null
        editorDraft = ""
        editorCursor = 0
        editorSavedScrollY = 0
        activeEpubBook = null
        activeEpubChapter = null
        activeEpubContent = null
        val generation = ++readerGeneration
        val extension = if (isEpubMimeType(externalMimeType)) {
            "epub"
        } else {
            DocumentFiles.resolveExternalTempExtension(externalName)
        }
        val status = ui.components.status(MiniStatus.LOADING, externalName)
        val body = ui.column().apply { addView(status) }
        val scaffold = ui.scrollPage(getString(R.string.reading), body)
        mountPage(scaffold.page, NavTransition.NONE, scaffold.scroll)
        readExecutor.execute {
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
                    externalMimeType = null
                    ensureStorageAndShowDirectory()
                } else {
                    deleteExternalTemp()
                    externalTemp = temp
                    activeFile = temp
                    characterIndex = null
                    if (extension == "epub") {
                        openEpubBook(temp, returnDir = null, transition = NavTransition.SWAP)
                    } else {
                        activeReader = FilePageReader(temp)
                        currentPageStart = 0L
                        pageStarts.clear()
                        showReader(transition = NavTransition.SWAP)
                    }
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

    private fun deleteEpubImageCache() {
        runCatching { EpubImageProvider.imageCacheDir(this).deleteRecursively() }
    }

    private fun cleanupOrphanedTempFiles() {
        val dir = cacheDir
        val imgDir = EpubImageProvider.imageCacheDir(this)
        val activeTempPath = externalTemp?.absolutePath
        readExecutor.execute {
            runCatching {
                dir.listFiles { file ->
                    file.isFile && file.name.startsWith("opened_") && file.absolutePath != activeTempPath
                }?.forEach { it.delete() }
                if (activeTempPath == null && imgDir.exists()) imgDir.deleteRecursively()
            }
        }
    }

    private fun confirmDeleteExternalSource(source: Uri) {
        val dialog = ui.components.confirm(
            title = getString(R.string.delete_original),
            message = externalName,
            confirmLabel = getString(R.string.delete),
            cancelLabel = getString(R.string.cancel),
            destructive = true,
        ) {
            MiniReadExecutors.submitWrite {
                val deleted = ExternalUriSupport.deleteExternalUri(this, source, privateAppDirs())
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    toast(getString(if (deleted) R.string.delete_original_done else R.string.delete_original_failed))
                    if (deleted) {
                        deleteExternalTemp()
                        deleteEpubImageCache()
                        activeExternal = false
                        externalSource = null
                        externalMimeType = null
                        MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                    }
                }
            }
        }
        showTrackedDialog(dialog)
    }

    private fun importExternalToLibrary() {
        val source = externalSource
        val tempCopy = externalTemp?.takeIf { it.isFile }
        if (source == null && tempCopy == null) return
        val targetDir = rootDirectory
        val fallback = if (isEpubMimeType(externalMimeType)) "book.epub" else "document.txt"
        val resolvedName = DocumentFiles.sanitizeFileName(source?.let(::queryDisplayName) ?: externalName, fallback)
        if (!DocumentFiles.isSupportedDocumentName(resolvedName)) {
            toast(getString(R.string.file_type_error))
            return
        }
        MiniReadExecutors.submitWrite {
            val copied = runCatching {
                val target = DocumentFiles.createUniqueFile(targetDir, resolvedName)
                val ok = when {
                    tempCopy != null && tempCopy.isFile -> {
                        val part = File(target.parentFile, ".${target.name}.${System.nanoTime()}.part")
                        try {
                            FileInputStream(tempCopy).use { input ->
                                FileOutputStream(part).use { output ->
                                    input.copyTo(output, 32 * 1024)
                                    output.flush()
                                    output.fd.sync()
                                }
                            }
                            part.renameTo(target)
                        } catch (_: Exception) {
                            part.delete()
                            false
                        }
                    }
                    source != null -> copyUriToFile(source, target)
                    else -> false
                }
                if (!ok) target.delete()
                ok
            }.getOrDefault(false)
            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                if (!copied) {
                    toast(getString(R.string.storage_error))
                    return@post
                }
                toast(getString(R.string.import_success))
                deleteExternalTemp()
                deleteEpubImageCache()
                activeExternal = false
                externalSource = null
                externalMimeType = null
                activeFile = null
                activeEpubBook = null
                activeEpubChapter = null
                activeEpubContent = null
                MiniHomeExit.finishWithoutTransition(this, removeTask = true)
            }
        }
    }

    private fun navigateBack() {
        when (screen) {
            Screen.DIRECTORY -> {
                if (!isHomeDirectory()) {
                    showDirectory(rootDirectory, NavTransition.POP)
                } else {
                    MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                }
            }
            Screen.SETTINGS -> showDirectory(effectiveDirectory(), NavTransition.POP)
            Screen.SETTINGS_APPEARANCE, Screen.SETTINGS_CROWN, Screen.SETTINGS_LANGUAGE, Screen.SETTINGS_LIBRARY, Screen.ABOUT ->
                showSettings(transition = NavTransition.POP)
            Screen.EPUB_CHAPTERS -> {
                if (activeExternal) {
                    MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                } else {
                    showDirectory(epubReturnDirectory ?: effectiveDirectory(), NavTransition.POP)
                }
            }
            Screen.READER -> {
                if (editorMode) finishEditingToDirectory() else {
                    flushProgressSave()
                    when {
                        isEpubReader -> showEpubChapters(NavTransition.POP)
                        activeExternal -> MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                        else -> showDirectory(effectiveDirectory(), NavTransition.POP)
                    }
                }
            }
            Screen.ACTIONS -> {
                if (actionTargetFolder != null) {
                    actionTargetFolder = null
                    showDirectory(effectiveDirectory(), NavTransition.POP)
                    return
                }
                when (actionOrigin) {
                    ActionOrigin.DIRECTORY -> showDirectory(effectiveDirectory(), NavTransition.POP)
                    ActionOrigin.EPUB_CHAPTERS -> showEpubChapters(NavTransition.POP)
                    ActionOrigin.READER -> {
                        if (isEpubReader) {
                            val chapter = activeEpubChapter!!
                            val jumpChar = actionProgress?.takeIf { it.adjusted }?.position
                            openEpubChapter(chapter, targetChar = jumpChar, transition = NavTransition.POP)
                        } else {
                            val jump = actionProgress?.takeIf { it.adjusted }?.let {
                                val source = it.source as? ProgressSource.Reader ?: return@let null
                                ProgressJump(source.index, it.position)
                            }
                            showReader(jump, transition = NavTransition.POP)
                        }
                    }
                    ActionOrigin.EDITOR -> {
                        val editorJump = actionProgress?.takeIf { it.adjusted }?.let {
                            val source = it.source as? ProgressSource.Editor ?: return@let null
                            EditorJump(source.index.offsetAtCharacter(it.position), it.position >= source.totalCharacters)
                        }
                        showReader(editorJump = editorJump, transition = NavTransition.POP)
                    }
                }
            }
        }
    }

    private fun navigateForward() {
        when (screen) {
            Screen.DIRECTORY -> if (isHomeDirectory()) showSettings(transition = NavTransition.PUSH)
            Screen.EPUB_CHAPTERS -> showActions(ActionOrigin.EPUB_CHAPTERS, NavTransition.PUSH)
            Screen.READER -> showActions(if (editorMode) ActionOrigin.EDITOR else ActionOrigin.READER, NavTransition.PUSH)
            Screen.SETTINGS, Screen.SETTINGS_APPEARANCE, Screen.SETTINGS_CROWN, Screen.SETTINGS_LANGUAGE, Screen.SETTINGS_LIBRARY, Screen.ABOUT, Screen.ACTIONS -> Unit
        }
    }

    private fun folderRow(entry: DirectoryEntry): View {
        val countText = getString(R.string.folder_item_count, entry.folderItemCount)
        val subtitle = if (entry.pinnedAt > 0L) "${getString(R.string.pinned_badge)}  ·  $countText" else countText
        return ui.components.itemRow(
            title = getString(R.string.bookshelf),
            subtitle = subtitle,
            leading = ui.folderLeadingIcon(),
            onLongClick = {
                showFolderActions(entry.file, NavTransition.PUSH)
                true
            },
        ) {
            recordLastOpened(entry.file)
            showDirectory(entry.file, NavTransition.PUSH)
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
                actionTargetFolder = null
                activeFile = file
                activeEpubBook = null
                activeEpubChapter = null
                showActions(ActionOrigin.DIRECTORY, NavTransition.PUSH)
                true
            },
        ) {
            activeExternal = false
            actionTargetFolder = null
            val currentDir = effectiveDirectory()
            recordLastOpened(file)
            if (isSameDir(currentDir, bookshelfDirectory)) {
                recordLastOpened(bookshelfDirectory)
            }
            if (DocumentFiles.isEpubName(file.name)) {
                openEpubBook(file, returnDir = currentDir, transition = NavTransition.PUSH)
            } else {
                activeFile = file
                activeReader = FilePageReader(file)
                currentPageStart = prefs.getLong(progressKey(file), 0L).coerceIn(0L, entry.length)
                pageStarts.clear()
                showReader(transition = NavTransition.PUSH)
            }
        }
    }

    private fun mountPage(
        view: View,
        transition: NavTransition = NavTransition.FADE,
        scrollView: ScrollView? = null,
        onEnd: (() -> Unit)? = null,
    ) {
        root.cancelActiveDrag()
        val oldView = activePageView
        activePageView = view
        activeScrollView = scrollView ?: findScrollView(view)
        view.setBackgroundColor(colors.background)
        syncBackCallback()
        syncCrownTarget()
        val effectiveTransition = if (motionEnabled) transition else NavTransition.NONE
        when {
            oldView === view -> {
                for (i in root.childCount - 1 downTo 0) {
                    val child = root.getChildAt(i)
                    if (child !== view) {
                        MiniTransitions.cancelAndReset(child)
                        root.removeViewAt(i)
                    }
                }
                MiniTransitions.cancelAndReset(view)
                if (view.parent !== root) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
                onEnd?.invoke()
            }
            effectiveTransition == NavTransition.PUSH && oldView != null -> {
                MiniTransitions.pushHorizontal(root, oldView, view, ui.tokens, onEnd)
            }
            effectiveTransition == NavTransition.POP && oldView != null -> {
                val dragOffset = maxOf(0f, oldView.translationX)
                MiniTransitions.popHorizontal(root, oldView, view, dragOffsetX = dragOffset, tokens = ui.tokens, onEnd = onEnd)
            }
            effectiveTransition == NavTransition.SWAP && oldView != null -> {
                MiniTransitions.swapContent(root, view, ui.tokens, onEnd)
            }
            effectiveTransition == NavTransition.NONE || effectiveTransition == NavTransition.PUSH || effectiveTransition == NavTransition.POP || effectiveTransition == NavTransition.SWAP -> {
                for (i in root.childCount - 1 downTo 0) {
                    val child = root.getChildAt(i)
                    if (child !== view) {
                        MiniTransitions.cancelAndReset(child)
                        root.removeViewAt(i)
                    }
                }
                MiniTransitions.cancelAndReset(view)
                if (view.parent !== root) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
                onEnd?.invoke()
            }
            else -> {
                for (i in root.childCount - 1 downTo 0) {
                    val child = root.getChildAt(i)
                    if (child !== view) {
                        MiniTransitions.cancelAndReset(child)
                        root.removeViewAt(i)
                    }
                }
                MiniTransitions.cancelAndReset(view)
                if (view.parent !== root) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
                MiniTransitions.enterFadeSlide(view, ui.tokens, fromRight = true, onEnd = onEnd)
            }
        }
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
        MiniWindowBars.configure(window, darkMode)
        MiniWindowBars.updateAppearance(window, darkMode)
        if (immersiveReader) setSystemBarsHidden(true)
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
