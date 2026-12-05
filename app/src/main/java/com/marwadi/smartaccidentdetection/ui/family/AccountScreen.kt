package com.marwadi.smartaccidentdetection.ui.family

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import androidx.core.content.ContextCompat
import com.marwadi.smartaccidentdetection.R
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.TextInputEditText

/** Shared accessible, scrollable presentation for account and family screens. */
open class AccountScreen : AppCompatActivity() {
    protected lateinit var content: LinearLayout
    protected fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.bg_base)); isFillViewport = true }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(32)) }
        scroll.addView(content)
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
    }
    protected fun label(text: String, size: Float = 16f, parent: LinearLayout = content): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(ContextCompat.getColor(context, R.color.text_primary)); setPadding(0, dp(8), 0, dp(8))
        if (size >= 20) { setTypeface(typeface, android.graphics.Typeface.BOLD); letterSpacing = -0.02f }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    protected fun field(hintText: String, type: Int = android.text.InputType.TYPE_CLASS_TEXT, parent: LinearLayout = content): EditText {
        val wrapper = TextInputLayout(this).apply {
            hint = hintText; boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat())
        }
        val input = TextInputEditText(wrapper.context).apply { inputType = type; minHeight = dp(56); setSingleLine(true) }
        wrapper.addView(input, LinearLayout.LayoutParams(-1, -2))
        parent.addView(wrapper, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        return input
    }
    protected fun button(text: String, parent: LinearLayout = content, action: () -> Unit): MaterialButton = MaterialButton(this).apply {
        this.text = text; isAllCaps = false; minHeight = dp(52); cornerRadius = dp(14)
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        setOnClickListener { action() }
    }
    protected fun card(parent: LinearLayout = content): LinearLayout {
        val card = MaterialCardView(this).apply {
            radius = dp(20).toFloat(); cardElevation = 0f
            strokeWidth = dp(1); strokeColor = ContextCompat.getColor(context, R.color.glass_border)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_elevated))
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(18)) }
        card.addView(body)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        return body
    }
}
