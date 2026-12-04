package com.abhi.ganasuno.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.abhi.ganasuno.R

internal fun Context.playlistDp(size: Int) = GlassFeatureStyle.dp(this, size)

internal fun Context.playlistText(value: String, size: Float, bold: Boolean = false) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(if (bold) GlassFeatureStyle.primary(context) else GlassFeatureStyle.secondary(context))
    if (bold) setTypeface(null, Typeface.BOLD)
}

internal fun Context.playlistAction(icon: Int, label: String, blue: Boolean = false) = ImageButton(this).apply {
    setImageResource(icon)
    contentDescription = label
    scaleType = ImageView.ScaleType.CENTER
    layoutParams = LinearLayout.LayoutParams(playlistDp(48), playlistDp(48))
    background = if (blue) GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ContextCompat.getColor(context, R.color.ice_blue))
    } else GlassFeatureStyle.surface(context, 24)
    imageTintList = ColorStateList.valueOf(
        if (blue) ContextCompat.getColor(context, R.color.midnight_blue) else GlassFeatureStyle.primary(context)
    )
    foreground = GlassFeatureStyle.ripple(context, 24)
}

internal class PlaylistRow(context: Context, preview: Boolean = false, add: Boolean = true) : LinearLayout(context) {
    private val cover = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        background = GlassFeatureStyle.surface(context, 10)
        clipToOutline = true
    }
    private val title = context.playlistText("", 15f, true).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitle = context.playlistText("", 13f).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    val play = if (preview) context.playlistAction(R.drawable.ic_play, "Play") else null
    val plus = if (add) context.playlistAction(R.drawable.ic_playlist_plus, "Add", blue = true) else null

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(context.playlistDp(8), context.playlistDp(6), context.playlistDp(8), context.playlistDp(6))
        background = GlassFeatureStyle.surface(context, 16)
        layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = context.playlistDp(6) }
        val size = context.playlistDp(50)
        addView(cover, LayoutParams(size, size))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(context.playlistDp(10), 0, context.playlistDp(8), 0)
            addView(title)
            addView(subtitle)
        }, LayoutParams(0, -2, 1f))
        play?.let(::addView)
        plus?.let { button ->
            if (play != null) (button.layoutParams as LayoutParams).marginStart = context.playlistDp(6)
            addView(button)
        }
    }

    fun bind(name: String, detail: String, thumbnail: String, storedCover: String = "") {
        title.text = name
        subtitle.text = detail
        val bitmap = PlaylistCover.fromStored(storedCover)
        if (bitmap == null) ImageLoader.load(thumbnail, cover, R.drawable.ic_placeholder)
        else {
            cover.tag = null
            cover.setImageBitmap(bitmap)
        }
    }

    fun markAdded(added: Boolean, label: String, action: () -> Unit) {
        plus?.apply {
            setImageResource(if (added) R.drawable.ic_playlist_check else R.drawable.ic_playlist_plus)
            contentDescription = if (added) "Added to $label" else "Add to $label"
            isEnabled = !added
            isSelected = added
            setOnClickListener { action() }
        }
    }
}

internal class PlaylistRows<T : Any>(
    key: (T) -> String,
    private val preview: Boolean = false,
    sameContents: (T, T) -> Boolean,
    private val bind: (PlaylistRow, T) -> Unit,
) : ListAdapter<T, PlaylistRows.Holder>(object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T, newItem: T) = key(oldItem) == key(newItem)
    override fun areContentsTheSame(oldItem: T, newItem: T) = sameContents(oldItem, newItem)
}) {
    class Holder(val row: PlaylistRow) : RecyclerView.ViewHolder(row)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(PlaylistRow(parent.context, preview))
    override fun onBindViewHolder(holder: Holder, position: Int) = bind(holder.row, getItem(position))
}
