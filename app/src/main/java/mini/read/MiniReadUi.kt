package mini.read

import android.app.Dialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import mini.ui.MiniAction
import mini.ui.MiniButtonStyle
import mini.ui.MiniConfirmStyle
import mini.ui.MiniDialogSwipe
import mini.ui.MiniHaptics
import mini.ui.MiniPageScaffold
import mini.ui.MiniThemeHelper
import mini.ui.MiniTokens
import mini.ui.MiniUi
import kotlin.math.roundToInt

internal class MiniReadUi(context: Context, dark: Boolean) {
    val tokens = if (dark) MiniTokens.Dark else MiniTokens.Light
    // Keep native selection handles and action modes aligned with MiniUI theme regardless of system uiMode.
    val widgetContext: Context = MiniThemeHelper.wrapWidgetContext(context, dark)
    val components = MiniUi(widgetContext, tokens)
    private val d = tokens.dimensions
    private val c = tokens.colors

    fun header(
        title: CharSequence,
        action: View? = null,
        leadingAction: View? = null,
        maxLines: Int = 2,
        onTitleClick: (() -> Unit)? = null,
    ): View = components.header(
        title = title,
        action = action,
        leadingAction = leadingAction,
        maxLines = maxLines,
        onTitleClick = onTitleClick,
    ).apply {
        val inset = if (widgetContext.resources.configuration.isScreenRound) 0 else dp(d.spaceMd)
        setPaddingRelative(inset, 0, inset, 0)
    }

    fun column(gapDp: Int = d.spaceXs): LinearLayout = components.column(gapDp)

    fun scroll(body: View, fillViewport: Boolean = true): ScrollView =
        components.scroll(body, fillViewport = fillViewport)

    fun scrollPage(
        title: CharSequence,
        body: LinearLayout,
        action: View? = null,
        leadingAction: View? = null,
        maxLines: Int = 2,
        onTitleClick: (() -> Unit)? = null,
    ): MiniPageScaffold {
        val root = components.page()
        val headerView = header(
            title = title,
            action = action,
            leadingAction = leadingAction,
            maxLines = maxLines,
            onTitleClick = onTitleClick,
        )
        val scroller = scroll(body, fillViewport = true)
        root.addView(headerView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return MiniPageScaffold(root, headerView, scroller, body)
    }

    fun readerPage(scroller: ScrollView): View = components.page().apply {
        addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    fun backIconButton(onClick: () -> Unit): ImageButton =
        components.iconButton(
            widgetContext.getDrawable(R.drawable.ic_arrow_back)!!,
            widgetContext.getString(R.string.back),
            onClick,
        )

    fun folderLeadingIcon(): View = ImageView(widgetContext).apply {
        val size = dp(24)
        layoutParams = LinearLayout.LayoutParams(size, size)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageResource(R.drawable.ic_folder)
        imageTintList = android.content.res.ColorStateList.valueOf(c.accent)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun settingsEntryRow(title: CharSequence, summary: CharSequence, onClick: () -> Unit): View {
        val chevron = ImageView(widgetContext).apply {
            val size = dp(18)
            layoutParams = LinearLayout.LayoutParams(size, size)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(R.drawable.ic_arrow_forward)
            imageTintList = android.content.res.ColorStateList.valueOf(c.muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return components.itemRow(
            title = title,
            subtitle = summary,
            trailing = chevron,
            onClick = {
                MiniHaptics.tap(chevron)
                onClick()
            },
        )
    }

    fun attachSwipe(dialog: Dialog): Dialog = dialog.also { MiniDialogSwipe.attach(it, tokens) }

    fun renameDialog(initialName: String, onSave: (String, done: (Boolean) -> Unit) -> Unit): Dialog {
        val context = widgetContext
        var saving = false
        val dialogRef = arrayOfNulls<Dialog>(1)
        val input = components.textField(
            initialText = initialName,
            hint = context.getString(R.string.rename_hint),
            singleLine = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        )
        val saveAction = MiniAction(
            label = context.getString(R.string.save),
            style = MiniButtonStyle.PRIMARY,
            dismissOnClick = false,
            onClick = {
                if (saving) return@MiniAction
                saving = true
                onSave(input.text.toString()) { success ->
                    saving = false
                    val dlg = dialogRef[0]
                    if (success && dlg != null && dlg.isShowing) dlg.dismiss()
                }
            },
        )
        val cancelAction = MiniAction(
            label = context.getString(R.string.cancel),
            style = MiniButtonStyle.SECONDARY,
            dismissOnClick = false,
            onClick = {
                if (!saving) dialogRef[0]?.cancel()
            },
        )
        return components.dialog(
            title = context.getString(R.string.rename),
            content = input,
            actions = listOf(saveAction, cancelAction),
            style = MiniConfirmStyle.CARD,
        ).also { dialogRef[0] = it }
    }

    fun newDocumentTypeDialog(onSelect: (extension: String) -> Unit): Dialog =
        components.dialog(
            title = widgetContext.getString(R.string.new_document),
            actions = listOf(
                MiniAction(label = ".txt", style = MiniButtonStyle.PRIMARY) { onSelect("txt") },
                MiniAction(label = ".md", style = MiniButtonStyle.SECONDARY) { onSelect("md") },
                MiniAction(label = widgetContext.getString(R.string.cancel), style = MiniButtonStyle.SECONDARY) {},
            ),
            style = MiniConfirmStyle.CARD,
        )

    private fun dp(value: Int): Int = (value * widgetContext.resources.displayMetrics.density).roundToInt()
}
