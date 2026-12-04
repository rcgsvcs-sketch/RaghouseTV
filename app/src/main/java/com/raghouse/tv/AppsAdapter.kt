package com.raghouse.tv

import android.animation.ObjectAnimator
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

enum class TileKind { APP, SETUP, SECURITY, SETTINGS, STOCK_HOME }

data class AppEntry(
    val id: String,
    val label: String,
    val kind: TileKind,
    val banner: Drawable? = null,
    val icon: Drawable? = null,
    val locked: Boolean = false,
)

/** The grid of app icons, styled like the Apple TV home screen. */
class AppsAdapter(
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit,
    private val onFocused: (Int) -> Unit,
) : RecyclerView.Adapter<AppsAdapter.Holder>() {

    private var items: List<AppEntry> = emptyList()
    private val tileColors = intArrayOf(0xFF1C2233.toInt(), 0xFF23304A.toInt(), 0xFF2B2440.toInt(), 0xFF1E3A3A.toInt(), 0xFF3A2A22.toInt())

    init {
        setHasStableIds(true)
    }

    fun submit(list: List<AppEntry>) {
        items = list
        notifyDataSetChanged()
    }

    fun itemAt(pos: Int): AppEntry? = items.getOrNull(pos)

    override fun getItemCount() = items.size
    override fun getItemId(position: Int) = items[position].id.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return Holder(v)
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val item = items[position]
        val ctx = h.itemView.context
        val density = ctx.resources.displayMetrics.density
        h.label.text = item.label
        h.itemView.contentDescription = item.label
        h.lockBadge.visibility = if (item.locked) View.VISIBLE else View.GONE

        h.card.background = GradientDrawable().apply {
            cornerRadius = 14f * density
            setColor(tileColors[position % tileColors.size])
        }
        h.card.clipToOutline = true

        val pad = (20 * density).toInt()
        when {
            item.banner != null -> {
                h.image.setImageDrawable(item.banner)
                h.image.scaleType = ImageView.ScaleType.CENTER_CROP
                h.image.setPadding(0, 0, 0, 0)
                h.initials.visibility = View.GONE
            }
            item.icon != null -> {
                h.image.setImageDrawable(item.icon)
                h.image.scaleType = ImageView.ScaleType.FIT_CENTER
                h.image.setPadding(pad, pad / 2, pad, pad / 2)
                h.initials.visibility = View.GONE
            }
            else -> {
                h.image.setImageDrawable(null)
                h.initials.text = initials(item.label)
                h.initials.visibility = View.VISIBLE
            }
        }

        h.itemView.setOnClickListener { onClick(item) }
        h.itemView.setOnLongClickListener { onLongClick(item); true }
        h.itemView.setOnFocusChangeListener { _, focused ->
            showFocus(h, focused)
            if (focused) onFocused(h.bindingAdapterPosition)
        }
        showFocus(h, h.itemView.hasFocus(), animate = false)
    }

    private fun showFocus(h: Holder, focused: Boolean, animate: Boolean = true) {
        val density = h.itemView.resources.displayMetrics.density
        val scale = if (focused) 1.16f else 1f
        val lift = if (focused) 18f * density else 0f
        if (animate) {
            h.card.animate().scaleX(scale).scaleY(scale).translationZ(lift)
                .setDuration(180).setInterpolator(DecelerateInterpolator()).start()
            h.label.animate().alpha(if (focused) 1f else 0f).setDuration(180).start()
            h.sheen.animate().alpha(if (focused) 1f else 0f).setDuration(180).start()
        } else {
            h.card.scaleX = scale; h.card.scaleY = scale; h.card.translationZ = lift
            h.label.alpha = if (focused) 1f else 0f
            h.sheen.alpha = if (focused) 1f else 0f
        }
        h.itemView.translationZ = if (focused) 20f * density else 0f
        if (focused && animate) sweepShine(h) else if (!focused) h.shine.alpha = 0f
    }

    /** A soft light that slides across the icon once, like light catching glass. */
    private fun sweepShine(h: Holder) {
        val w = h.card.width.toFloat().takeIf { it > 0 } ?: return
        h.shine.alpha = 1f
        ObjectAnimator.ofFloat(h.shine, View.TRANSLATION_X, -h.shine.width.toFloat() * 1.5f, w + h.shine.width).apply {
            duration = 650
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    private fun initials(title: String): String =
        title.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val card: FrameLayout = v.findViewById(R.id.card)
        val image: ImageView = v.findViewById(R.id.image)
        val initials: TextView = v.findViewById(R.id.initials)
        val label: TextView = v.findViewById(R.id.label)
        val sheen: View = v.findViewById(R.id.sheen)
        val shine: View = v.findViewById(R.id.shine)
        val lockBadge: TextView = v.findViewById(R.id.lockBadge)
    }
}
