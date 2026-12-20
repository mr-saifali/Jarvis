package com.jarvis.agent.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.jarvis.agent.R

private val NUDGE_CARBON = 0xE809090D.toInt()
private val NUDGE_GRAPHITE = 0xE814171D.toInt()
private val NUDGE_RECESSED = 0xD922262E.toInt()
private val NUDGE_CHAMPAGNE = 0xFFC9A86A.toInt()
private val NUDGE_CHAMPAGNE_DIM = 0xFF8A7147.toInt()
private val NUDGE_SOFT_BRASS = 0xFFE5D3B3.toInt()
private val NUDGE_IVORY = 0xFFF3EFE6.toInt()
private val NUDGE_ASH = 0xFFAAA49A.toInt()
private val NUDGE_MUTED = 0xFF858079.toInt()
private val NUDGE_SAGE = 0xFF72B895.toInt()
private val NUDGE_AMBER = 0xFFE0A05A.toInt()
private val NUDGE_OXIDE = 0xFFE08376.toInt()
private val NUDGE_HAIRLINE = 0xFF3A352E.toInt()

/** Real Android views for the single overlay window; deliberately independent of app theme mode. */
internal class FloatingNudgeOverlayView(context: Context) : FrameLayout(context) {
    var onAction: (String) -> Unit = {}
    var onCatalogAction: (NudgeQuickAction) -> Unit = {}

    val orb = FrameLayout(context)
    val pill = LinearLayout(context)
    val card = LinearLayout(context)
    val inputText = EditText(context)
    val cardScroll = ScrollView(context)

    private val orbDot = View(context)
    private val pillDot = View(context)
    private val pillStatus = TextView(context)
    private val pillMessage = TextView(context)
    private val cardDot = View(context)
    private val cardStatus = TextView(context)
    private val cardTask = TextView(context)
    private val cardMessage = TextView(context)
    private val cardDetail = TextView(context)
    private val receiptText = TextView(context)
    private val progress = ProgressBar(context)
    private val contextualRow = LinearLayout(context)
    private val catalogList = LinearLayout(context)
    private val voiceButton = TextView(context)
    private val sendButton = TextView(context)
    private val screenButton = TextView(context)
    private val reviewPanel = LinearLayout(context)
    private val reviewText = TextView(context)
    private val reviewConfirm = TextView(context)

    init {
        buildOrb()
        buildPill()
        buildCard()
        addView(orb, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pill, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        orb.visibility = View.VISIBLE
        pill.visibility = View.GONE
        card.visibility = View.GONE
    }

    private fun buildOrb() {
        orb.contentDescription = "Open Marcus companion. Drag to move."
        orb.isClickable = true
        orb.isFocusable = true
        val disc = FrameLayout(context).apply {
            background = drawable(NUDGE_GRAPHITE, dp(26).toFloat(), NUDGE_CHAMPAGNE_DIM)
            elevation = dp(7).toFloat()
        }
        disc.addView(TextView(context).apply {
            text = "M"
            gravity = Gravity.CENTER
            setTextColor(NUDGE_SOFT_BRASS)
            textSize = 23f
            typeface = font(R.font.instrument_serif)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        orbDot.background = drawable(NUDGE_SAGE, dp(5).toFloat())
        disc.addView(orbDot, LayoutParams(dp(7), dp(7)).apply {
            gravity = Gravity.END or Gravity.BOTTOM
            rightMargin = dp(5)
            bottomMargin = dp(5)
        })
        val ring = View(context).apply {
            background = drawable(0x553A352E.toInt(), dp(31).toFloat(), 0x668A7147.toInt())
        }
        orb.addView(ring, LayoutParams(dp(62), dp(62)).apply { gravity = Gravity.CENTER })
        orb.addView(disc, LayoutParams(dp(50), dp(50)).apply { gravity = Gravity.CENTER })
    }

    private fun buildPill() {
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.setPadding(dp(15), dp(12), dp(13), dp(12))
        pill.background = drawable(NUDGE_GRAPHITE, dp(23).toFloat(), NUDGE_HAIRLINE)
        pill.elevation = dp(9).toFloat()
        pill.isClickable = true
        pill.isFocusable = true
        pillDot.background = drawable(NUDGE_SAGE, dp(4).toFloat())
        pill.addView(pillDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            rightMargin = dp(10)
        })
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        pillStatus.textSize = 9f
        pillStatus.typeface = font(R.font.ibm_plex_mono_medium)
        pillStatus.setTextColor(NUDGE_CHAMPAGNE)
        pillStatus.maxLines = 1
        pillStatus.ellipsize = TextUtils.TruncateAt.END
        copy.addView(pillStatus, matchWidth())
        pillMessage.textSize = 14f
        pillMessage.typeface = font(R.font.geist)
        pillMessage.setTextColor(NUDGE_IVORY)
        pillMessage.maxLines = 2
        pillMessage.ellipsize = TextUtils.TruncateAt.END
        pillMessage.setLineSpacing(0f, 1.12f)
        copy.addView(pillMessage, matchWidth().apply { topMargin = dp(4) })
        pill.addView(copy, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        pill.addView(TextView(context).apply {
            text = "OPEN"
            textSize = 9f
            typeface = font(R.font.ibm_plex_mono_medium)
            setTextColor(NUDGE_SOFT_BRASS)
            setPadding(dp(10), dp(8), 0, dp(8))
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildCard() {
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(16), dp(14), dp(16), dp(14))
        card.background = drawable(NUDGE_CARBON, dp(24).toFloat(), NUDGE_CHAMPAGNE_DIM)
        card.elevation = dp(12).toFloat()
        card.clipToOutline = true

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "MARCUS"
            textSize = 17f
            typeface = font(R.font.instrument_serif)
            setTextColor(NUDGE_SOFT_BRASS)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(actionButton("MINIMIZE", "minimize"), LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT
        ))
        card.addView(header, matchWidth().apply { bottomMargin = dp(10) })

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardDot.background = drawable(NUDGE_SAGE, dp(4).toFloat())
        statusRow.addView(cardDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(8) })
        cardStatus.textSize = 9f
        cardStatus.typeface = font(R.font.ibm_plex_mono_medium)
        cardStatus.setTextColor(NUDGE_CHAMPAGNE)
        cardStatus.maxLines = 2
        cardStatus.ellipsize = TextUtils.TruncateAt.END
        statusRow.addView(cardStatus, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        progress.visibility = View.GONE
        progress.indeterminateTintList = ColorStateList.valueOf(NUDGE_CHAMPAGNE)
        statusRow.addView(progress, LinearLayout.LayoutParams(dp(22), dp(22)).apply {
            leftMargin = dp(8)
        })
        card.addView(statusRow, matchWidth().apply { bottomMargin = dp(10) })

        cardScroll.isFillViewport = true
        cardScroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        cardTask.textSize = 11f
        cardTask.typeface = font(R.font.ibm_plex_mono)
        cardTask.setTextColor(NUDGE_MUTED)
        cardTask.maxLines = 3
        cardTask.ellipsize = TextUtils.TruncateAt.END
        content.addView(cardTask, matchWidth().apply { bottomMargin = dp(8) })

        cardMessage.textSize = 16f
        cardMessage.typeface = font(R.font.geist)
        cardMessage.setTextColor(NUDGE_IVORY)
        cardMessage.setLineSpacing(0f, 1.18f)
        cardMessage.maxLines = 8
        cardMessage.ellipsize = TextUtils.TruncateAt.END
        content.addView(cardMessage, matchWidth().apply { bottomMargin = dp(8) })

        cardDetail.textSize = 12f
        cardDetail.typeface = font(R.font.geist)
        cardDetail.setTextColor(NUDGE_ASH)
        cardDetail.setLineSpacing(0f, 1.15f)
        cardDetail.maxLines = Int.MAX_VALUE
        cardDetail.ellipsize = null
        content.addView(cardDetail, matchWidth().apply { bottomMargin = dp(10) })

        receiptText.textSize = 10f
        receiptText.typeface = font(R.font.ibm_plex_mono)
        receiptText.setTextColor(NUDGE_ASH)
        receiptText.setLineSpacing(0f, 1.2f)
        receiptText.maxLines = Int.MAX_VALUE
        receiptText.ellipsize = null
        receiptText.background = drawable(NUDGE_RECESSED, dp(12).toFloat(), NUDGE_HAIRLINE)
        receiptText.setPadding(dp(11), dp(10), dp(11), dp(10))
        content.addView(receiptText, matchWidth().apply { bottomMargin = dp(10) })

        contextualRow.orientation = LinearLayout.HORIZONTAL
        content.addView(contextualRow, matchWidth().apply { bottomMargin = dp(10) })

        content.addView(TextView(context).apply {
            text = "CATALOG ACTIONS · REQUIREMENTS CHECKED"
            textSize = 8f
            typeface = font(R.font.ibm_plex_mono_medium)
            setTextColor(NUDGE_MUTED)
            setPadding(0, dp(2), 0, dp(7))
        }, matchWidth())
        catalogList.orientation = LinearLayout.VERTICAL
        content.addView(catalogList, matchWidth().apply { bottomMargin = dp(10) })

        inputText.hint = "Type a request…"
        inputText.setHintTextColor(NUDGE_MUTED)
        inputText.setTextColor(NUDGE_IVORY)
        inputText.textSize = 14f
        inputText.typeface = font(R.font.geist)
        inputText.background = drawable(NUDGE_RECESSED, dp(13).toFloat(), NUDGE_HAIRLINE)
        inputText.setPadding(dp(12), dp(11), dp(12), dp(11))
        inputText.maxLines = 3
        inputText.isSingleLine = false
        inputText.contentDescription = "Request text"
        content.addView(inputText, matchWidth().apply { bottomMargin = dp(8) })

        voiceButton.configureButton("Voice", "voice")
        sendButton.configureButton("Send", "send", primary = true)
        content.addView(buttonRow(voiceButton, sendButton), matchWidth().apply { bottomMargin = dp(8) })
        screenButton.configureButton("Screen text", "screen_text")
        val console = actionButton("Full assistant", "open", primary = false)
        content.addView(buttonRow(screenButton, console), matchWidth().apply { bottomMargin = dp(8) })
        content.addView(TextView(context).apply {
            text = "Screen text is explicit-tap, local accessibility text only. Password/editable fields are excluded; no screenshot or vision claim. Other-app notification titles/messages stay out of this overlay."
            textSize = 9f
            typeface = font(R.font.ibm_plex_mono)
            setTextColor(NUDGE_MUTED)
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(2), 0, dp(10))
        }, matchWidth())

        buildReviewPanel()
        content.addView(reviewPanel, matchWidth())
        cardScroll.addView(content, FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ))
        card.addView(cardScroll, LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
    }

    private fun buildReviewPanel() {
        reviewPanel.orientation = LinearLayout.VERTICAL
        reviewPanel.visibility = View.GONE
        reviewPanel.background = drawable(NUDGE_RECESSED, dp(14).toFloat(), NUDGE_CHAMPAGNE_DIM)
        reviewPanel.setPadding(dp(12), dp(12), dp(12), dp(12))
        reviewPanel.addView(TextView(context).apply {
            text = "EXPLICIT REVIEW"
            textSize = 9f
            typeface = font(R.font.ibm_plex_mono_medium)
            setTextColor(NUDGE_CHAMPAGNE)
            setPadding(0, 0, 0, dp(8))
        }, matchWidth())
        reviewText.textSize = 12f
        reviewText.typeface = font(R.font.geist)
        reviewText.setTextColor(NUDGE_IVORY)
        reviewText.setLineSpacing(0f, 1.18f)
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(reviewText, FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ))
        }
        reviewPanel.addView(scroll, matchWidth().apply {
            height = dp(190)
            bottomMargin = dp(9)
        })
        reviewConfirm.configureButton("Confirm", "review_confirm", primary = true)
        val back = actionButton("Back", "review_back")
        reviewPanel.addView(buttonRow(reviewConfirm, back), matchWidth())
    }

    fun render(
        model: NudgeUiModel,
        contextualActions: List<NudgeQuickAction>,
        catalogActions: List<NudgeQuickAction>,
        receipts: String
    ) {
        val target = when {
            model.expanded -> card
            model.state == FloatingNudgeState.IDLE -> orb
            else -> pill
        }
        listOf(orb, pill, card).forEach { view ->
            if (view === target) {
                if (view.visibility != View.VISIBLE) {
                    view.animate().cancel()
                    view.alpha = 0f
                    view.scaleX = 0.97f
                    view.scaleY = 0.97f
                    view.visibility = View.VISIBLE
                    view.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(NUDGE_TRANSITION_MS)
                        .start()
                }
            } else {
                view.animate().cancel()
                view.visibility = View.GONE
            }
        }

        val tone = toneFor(model.state)
        orbDot.background = drawable(tone, dp(4).toFloat())
        pillDot.background = drawable(tone, dp(4).toFloat())
        cardDot.background = drawable(tone, dp(4).toFloat())
        pillStatus.text = compactNudgeText(model.status.uppercase(), 30)
        pillStatus.setTextColor(tone)
        pillMessage.text = compactNudgeText(model.message.ifBlank { model.status }, 72)
        pill.contentDescription = "${model.status}. ${pillMessage.text}. Open card."
        cardStatus.text = model.status
        cardStatus.setTextColor(tone)
        cardTask.text = model.task
        cardTask.visibility = if (model.task.isBlank()) View.GONE else View.VISIBLE
        cardMessage.text = model.message.ifBlank { "How can I help?" }
        cardDetail.text = model.detail
        cardDetail.visibility = if (model.detail.isBlank()) View.GONE else View.VISIBLE
        receiptText.text = receipts
        receiptText.visibility = if (receipts.isBlank()) View.GONE else View.VISIBLE
        progress.visibility = if (model.showProgress || model.waveformActive) View.VISIBLE else View.GONE
        progress.contentDescription = if (model.waveformActive) model.status else null

        val controlsEnabled = !model.busy && !model.persistent
        val voiceRetry = model.state == FloatingNudgeState.ERROR && model.task == "Voice"
        setContextActions(contextualActions)
        setCatalogActions(catalogActions, enabled = controlsEnabled)
        inputText.isEnabled = controlsEnabled
        inputText.alpha = if (controlsEnabled) 1f else 0.55f
        sendButton.isEnabled = controlsEnabled
        sendButton.alpha = if (controlsEnabled) 1f else 0.5f
        voiceButton.text = if (model.state == FloatingNudgeState.LISTENING) "Stop listening" else "Voice"
        voiceButton.isEnabled = controlsEnabled || model.state == FloatingNudgeState.LISTENING || voiceRetry
        voiceButton.alpha = if (voiceButton.isEnabled) 1f else 0.5f
        screenButton.isEnabled = controlsEnabled
        screenButton.alpha = if (controlsEnabled) 1f else 0.5f
    }

    private fun setContextActions(actions: List<NudgeQuickAction>) {
        contextualRow.removeAllViews()
        actions.take(2).forEachIndexed { index, action ->
            val button = actionButton(action.label, "context:${action.id}")
            val params = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            if (index > 0) params.leftMargin = dp(8)
            contextualRow.addView(button, params)
        }
        contextualRow.visibility = if (contextualRow.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun setCatalogActions(actions: List<NudgeQuickAction>, enabled: Boolean) {
        catalogList.removeAllViews()
        actions.forEachIndexed { index, action ->
            val suffix = if (action.requiresReview) " · review" else ""
            val button = actionButton(action.label + suffix, "catalog")
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else 0.5f
            button.setOnClickListener { onCatalogAction(action) }
            catalogList.addView(button, matchWidth().apply {
                if (index > 0) topMargin = dp(7)
            })
        }
        catalogList.visibility = if (catalogList.childCount == 0) View.GONE else View.VISIBLE
    }

    fun showReview(text: String, confirmLabel: String, confirmEnabled: Boolean) {
        reviewText.text = text
        reviewConfirm.text = confirmLabel
        reviewConfirm.isEnabled = confirmEnabled
        reviewConfirm.alpha = if (confirmEnabled) 1f else 0.5f
        reviewPanel.visibility = View.VISIBLE
        cardScroll.post { cardScroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun hideReview() {
        reviewPanel.visibility = View.GONE
    }

    fun focusInput() {
        inputText.requestFocus()
        inputText.post {
            val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            manager.showSoftInput(inputText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun toneFor(state: FloatingNudgeState): Int = when (state) {
        FloatingNudgeState.ERROR -> NUDGE_OXIDE
        FloatingNudgeState.NUDGE -> NUDGE_AMBER
        FloatingNudgeState.LISTENING,
        FloatingNudgeState.THINKING,
        FloatingNudgeState.EXECUTING -> NUDGE_CHAMPAGNE
        FloatingNudgeState.RESULT -> NUDGE_SAGE
        else -> NUDGE_SAGE
    }

    private fun actionButton(label: String, action: String, primary: Boolean = false) =
        TextView(context).apply { configureButton(label, action, primary) }

    private fun TextView.configureButton(label: String, action: String, primary: Boolean = false) {
        text = label
        gravity = Gravity.CENTER
        setTextColor(if (primary) NUDGE_CARBON else NUDGE_SOFT_BRASS)
        textSize = 10f
        typeface = font(R.font.ibm_plex_mono_medium)
        background = drawable(
            if (primary) NUDGE_CHAMPAGNE else NUDGE_RECESSED,
            dp(12).toFloat(),
            if (primary) null else NUDGE_HAIRLINE
        )
        setPadding(dp(9), dp(10), dp(9), dp(10))
        minHeight = dp(44)
        isClickable = true
        isFocusable = true
        setOnClickListener { onAction(action) }
    }

    private fun buttonRow(first: View, second: View) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(first, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(second, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(8)
        })
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LayoutParams.MATCH_PARENT,
        LayoutParams.WRAP_CONTENT
    )

    private fun drawable(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun font(resource: Int): Typeface =
        ResourcesCompat.getFont(context, resource) ?: Typeface.DEFAULT

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
