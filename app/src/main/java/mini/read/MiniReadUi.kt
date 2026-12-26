package mini.read

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import mini.ui.MiniButtonStyle
import mini.ui.MiniTokens
import mini.ui.MiniUi
import kotlin.math.roundToInt

internal class MiniReadUi(context: Context, dark: Boolean) {
    val tokens = if (dark) MiniTokens.Dark else MiniTokens.Light
    val widgetContext = if (dark) context else ContextThemeWrapper(context, R.style.AppTheme_LightWidgets)
    val components = MiniUi(widgetContext, tokens)
    private val d = tokens.dimensions
    private val c = tokens.colors

    fun header(title: CharSequence, maxLines: Int = 2): View =
        components.header(title).apply {
            // MiniUI 0.1.1 still does not expose title truncation on its header.
            val inset = if (widgetContext.resources.configuration.isScreenRound) 0 else dp(d.spaceMd)
            setPaddingRelative(inset, 0, inset, 0)
            (this as? LinearLayout)?.let { row ->
                (row.getChildAt(0) as? TextView)?.apply {
                    this.maxLines = maxLines
                    ellipsize = TextUtils.TruncateAt.END
                }
            }
        }

    fun column(): LinearLayout = LinearLayout(widgetContext).apply { orientation = LinearLayout.VERTICAL }

    fun scroll(body: View): ScrollView = ScrollView(widgetContext).apply {
        isFillViewport = true
        addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun scrollPage(title: CharSequence, body: View): View = components.page().apply {
        addView(header(title), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll(body), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    fun addRow(parent: LinearLayout, row: View) {
        parent.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(d.spaceXs)
        })
    }

    fun renameDialog(initialName: String, onSave: (String, done: (Boolean) -> Unit) -> Unit): Dialog {
        val context = widgetContext
        val title = context.getString(R.string.rename)
        val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val border = dp(1).coerceAtLeast(1)
        var saving = false
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setText(initialName)
            setSelection(length())
            hint = context.getString(R.string.rename_hint)
            setTextColor(c.onSurface)
            setHintTextColor(c.muted)
            backgroundTintList = ColorStateList.valueOf(c.accent)
            minHeight = dp(d.touchMin)
        }
        val body = column().apply {
            val inset = dp(d.spaceMd)
            setPadding(inset, dp(d.spaceXs), inset, dp(d.spaceSm))
            addView(components.header(title).apply {
                (this as? LinearLayout)?.let { row ->
                    (row.getChildAt(0) as? TextView)?.apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addRow(this, input)
            addRow(this, components.button(context.getString(R.string.save)) {
                if (saving) return@button
                saving = true
                onSave(input.text.toString()) { success ->
                    saving = false
                    if (success && dialog.isShowing) dialog.dismiss()
                }
            })
            addRow(this, components.button(context.getString(R.string.cancel), MiniButtonStyle.SECONDARY) {
                if (!saving) dialog.cancel()
            })
        }
        val card = scroll(body).apply {
            background = GradientDrawable().apply {
                setColor(c.background)
                setStroke(border, c.outline)
                cornerRadius = dp(d.radius).toFloat()
            }
        }
        // Mirror MiniUI 0.1.1 confirm() round-screen safe insets inside dialogs.
        val outer = FrameLayout(context).apply {
            val config = context.resources.configuration
            val widthPx = context.resources.displayMetrics.widthPixels
            val heightPx = context.resources.displayMetrics.heightPixels
            val shortSide = minOf(widthPx, heightPx)
            val horizontal = if (config.isScreenRound) {
                maxOf(dp(d.pageMargin), (shortSide * (d.roundHorizontalPercent / 100f)).roundToInt())
            } else dp(d.pageMargin)
            val vertical = if (config.isScreenRound) {
                maxOf(dp(d.spaceXs), (shortSide * (d.roundVerticalPercent / 100f)).roundToInt())
            } else dp(d.spaceXs)
            setPadding(horizontal, vertical, horizontal, vertical)
            addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        }
        dialog.setTitle(title)
        dialog.setContentView(outer)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        return dialog
    }

    private fun dp(value: Int): Int = (value * widgetContext.resources.displayMetrics.density).roundToInt()
}
