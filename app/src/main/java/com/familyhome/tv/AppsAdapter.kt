package com.familyhome.tv

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

enum class TileKind { APP, SETUP, SETTINGS, STOCK_HOME }

data class AppEntry(
    val id: String,
    val label: String,
    val kind: TileKind,
    val banner: Drawable? = null,
    val icon: Drawable? = null,
    val locked: Boolean = false,
)

class AppsAdapter(
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit,
) : RecyclerView.Adapter<AppsAdapter.Holder>() {

    private var items: List<AppEntry> = emptyList()
    private val colors = intArrayOf(0xFF1C2233.toInt(), 0xFF23304A.toInt(), 0xFF2B2440.toInt(), 0xFF1E3A3A.toInt(), 0xFF3A2A22.toInt())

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
        h.label.text = if (item.locked) "🔒 ${item.label}" else item.label
        h.itemView.contentDescription = item.label

        val bg = GradientDrawable().apply {
            cornerRadius = 12f * ctx.resources.displayMetrics.density
            setColor(colors[position % colors.size])
        }
        h.card.background = bg
        h.card.clipToOutline = true

        val pad = (18 * ctx.resources.displayMetrics.density).toInt()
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
        h.itemView.setOnFocusChangeListener { _, focused -> showFocus(h, focused) }
        showFocus(h, h.itemView.hasFocus(), animate = false)
    }

    private fun showFocus(h: Holder, focused: Boolean, animate: Boolean = true) {
        val s = if (focused) 1.12f else 1f
        if (animate) {
            h.card.animate().scaleX(s).scaleY(s).setDuration(140).start()
            h.label.animate().alpha(if (focused) 1f else 0.7f).setDuration(140).start()
        } else {
            h.card.scaleX = s; h.card.scaleY = s
            h.label.alpha = if (focused) 1f else 0.7f
        }
        h.card.foreground = if (focused) ContextCompat.getDrawable(h.itemView.context, R.drawable.card_ring) else null
        h.itemView.translationZ = if (focused) 10f else 0f
    }

    private fun initials(title: String): String =
        title.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val card: FrameLayout = v.findViewById(R.id.card)
        val image: ImageView = v.findViewById(R.id.image)
        val initials: TextView = v.findViewById(R.id.initials)
        val label: TextView = v.findViewById(R.id.label)
    }
}
