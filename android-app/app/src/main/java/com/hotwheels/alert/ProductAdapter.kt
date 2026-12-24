package com.hotwheels.alert

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation

class ProductAdapter(
    private val onBuyClick: (StoreProduct) -> Unit,
) : RecyclerView.Adapter<ProductAdapter.ProductVH>() {

    private var items: List<StoreProduct> = emptyList()
    private var lastAnimatedPos = -1

    fun submitList(newItems: List<StoreProduct>) {
        items = newItems
        lastAnimatedPos = -1
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProductVH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_product_card, parent, false)
        return ProductVH(view)
    }

    override fun onBindViewHolder(holder: ProductVH, position: Int) {
        val item = items[position]
        holder.bind(item, onBuyClick)
        if (position > lastAnimatedPos) {
            val anim = AnimationUtils.loadAnimation(holder.itemView.context, R.anim.card_enter)
            holder.itemView.startAnimation(anim)
            lastAnimatedPos = position
        }
    }

    override fun getItemCount(): Int = items.size

    class ProductVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivPhoto: ImageView = itemView.findViewById(R.id.ivCarPhoto)
        private val tvStoreBadge: TextView = itemView.findViewById(R.id.tvStoreBadge)
        private val tvStockBadge: TextView = itemView.findViewById(R.id.tvStockBadge)
        private val tvRareBadge: TextView = itemView.findViewById(R.id.tvRareBadge)
        private val tvName: TextView = itemView.findViewById(R.id.tvCarName)
        private val tvPrice: TextView = itemView.findViewById(R.id.tvCarPrice)
        private val btnBuy: Button = itemView.findViewById(R.id.btnBuyNow)

        fun bind(product: StoreProduct, onBuyClick: (StoreProduct) -> Unit) {
            tvName.text = product.name
            tvPrice.text = MultiStoreChecker.formatPrice(product.price)

            tvStoreBadge.text = product.store.uppercase()
            when (product.store.lowercase()) {
                "blinkit" -> {
                    tvStoreBadge.setTextColor(Color.parseColor("#F8CB46"))
                    tvStoreBadge.setBackgroundResource(R.drawable.badge_store_blinkit)
                }
                "firstcry" -> {
                    tvStoreBadge.setTextColor(Color.parseColor("#C084FC"))
                    tvStoreBadge.setBackgroundResource(R.drawable.badge_store_firstcry)
                }
                "toycra" -> {
                    tvStoreBadge.setTextColor(Color.parseColor("#00B4FF"))
                    tvStoreBadge.setBackgroundResource(R.drawable.badge_store_toycra)
                }
                else -> {
                    tvStoreBadge.setTextColor(Color.parseColor("#FF5714"))
                    tvStoreBadge.setBackgroundResource(R.drawable.badge_store_funcorp)
                }
            }

            when (product.status) {
                StockStatus.IN_STOCK -> {
                    tvStockBadge.text = "IN STOCK"
                    tvStockBadge.setTextColor(Color.parseColor("#4ADE80"))
                    tvStockBadge.setBackgroundResource(R.drawable.badge_in_stock)
                }
                StockStatus.COMING_SOON -> {
                    tvStockBadge.text = "COMING SOON"
                    tvStockBadge.setTextColor(Color.parseColor("#FBBF24"))
                    tvStockBadge.setBackgroundResource(R.drawable.badge_coming_soon)
                }
                StockStatus.OUT_OF_STOCK -> {
                    tvStockBadge.text = "SOLD OUT"
                    tvStockBadge.setTextColor(Color.parseColor("#94A3B8"))
                    tvStockBadge.setBackgroundResource(R.drawable.badge_out_stock)
                }
            }

            if (product.isPriorityMatch || product.isRare) {
                tvRareBadge.visibility = View.VISIBLE
                tvRareBadge.text = if (product.isPriorityMatch) "PRIORITY" else "RARE"
            } else {
                tvRareBadge.visibility = View.GONE
            }

            btnBuy.text = if (product.packageName.isNotEmpty()) "Open App ↗" else "Buy Now ↗"

            if (product.imageUrl.isNotBlank()) {
                ivPhoto.load(product.imageUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_car_placeholder)
                    error(R.drawable.ic_car_placeholder)
                    transformations(RoundedCornersTransformation(16f))
                }
            } else {
                ivPhoto.setImageResource(R.drawable.ic_car_placeholder)
            }

            btnBuy.setOnClickListener { onBuyClick(product) }
            itemView.setOnClickListener { onBuyClick(product) }
        }
    }
}
