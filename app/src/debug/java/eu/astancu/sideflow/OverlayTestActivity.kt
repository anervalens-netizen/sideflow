package eu.astancu.sideflow

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView

/** Visible IME target used only by debug instrumentation; absent from release builds. */
class OverlayTestActivity : Activity() {
    lateinit var editor: EditText
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
        val root = FrameLayout(this).apply { isFocusableInTouchMode = true }
        root.addView(TextView(this).apply {
            text = "SideFlow overlay test host"
            textSize = 18f
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(24)
            leftMargin = dp(24)
        })
        editor = EditText(this).apply {
            hint = "IME test input"
            contentDescription = "SideFlow IME test input"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minimumHeight = dp(48)
        }
        root.addView(editor, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = dp(72)
            leftMargin = dp(24)
            rightMargin = dp(24)
        })
        setContentView(root)
        root.requestFocus()
    }
}
