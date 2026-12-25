package com.hotwheels.alert

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation

class ComingSoonAdapter(
    private val onItemClick: (StoreProduct) -> Unit,
) : RecyclerView.Adapter<ComingSoonAdapter.SoonVH>() {

    private var items: List<StoreProduct> = emptyList()

    fun submitList(newItems: List<StoreProduct>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SoonVH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_coming_soon_card, parent, false)
        return SoonVH(view)
    }

    override fun onBindViewHolder(holder: SoonVH, position: Int) {
        holder.bind(items[position], onItemClick)
    }

    override fun getItemCount(): Int = items.size

    class SoonVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivPhoto: ImageView = itemView.findViewById(R.id.ivComingSoonPhoto)
        private val tvStore: TextView = itemView.findViewById(R.id.tvComingSoonStore)
        private val tvName: TextView = itemView.findViewById(R.id.tvComingSoonName)
        private val tvPrice: TextView = itemView.findViewById(R.id.tvComingSoonPrice)

        fun bind(product: StoreProduct, onItemClick: (StoreProduct) -> Unit) {
            tvStore.text = product.store.uppercase()
            tvStore.setTextColor(
                when (product.store.lowercase()) {
                    "blinkit" -> Color.parseColor("#9A6700")
                    "zepto" -> Color.parseColor("#6D28D9")
                    "instamart" -> Color.parseColor("#EA580C")
                    "firstcry" -> Color.parseColor("#7E22CE")
                    else -> Color.parseColor("#4D7C0F")
                },
            )
            tvName.text = product.name
            tvPrice.text = MultiStoreChecker.formatPrice(product.price)

            if (product.imageUrl.isNotBlank()) {
                ivPhoto.load(product.imageUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_car_placeholder)
                    error(R.drawable.ic_car_placeholder)
                    transformations(RoundedCornersTransformation(12f))
                }
            } else {
                ivPhoto.setImageResource(R.drawable.ic_car_placeholder)
            }

            itemView.setOnClickListener { onItemClick(product) }
        }
    }
}
