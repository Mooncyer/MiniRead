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
            // MiniUI 0.1.0 does not expose title truncation on its header.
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

    fun renameDialog(initialName: String, onSave: (String) -> Boolean): Dialog {
        val context = widgetContext
        val title = context.getString(R.string.rename)
        val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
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
            addView(header(title), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addRow(this, input)
            addRow(this, components.button(context.getString(R.string.save)) {
                if (onSave(input.text.toString())) dialog.dismiss()
            })
            addRow(this, components.button(context.getString(R.string.cancel), MiniButtonStyle.SECONDARY) {
                dialog.cancel()
            })
        }
        dialog.setTitle(title)
        dialog.setContentView(scroll(body).apply {
            background = GradientDrawable().apply {
                setColor(c.surface)
                cornerRadius = dp(d.radius).toFloat()
            }
        })
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        return dialog
    }

    private fun dp(value: Int): Int = (value * widgetContext.resources.displayMetrics.density).roundToInt()
}
