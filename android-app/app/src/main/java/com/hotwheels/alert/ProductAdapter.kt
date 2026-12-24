package com.hotwheels.alert

import android.graphics.Color
import android.graphics.Paint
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
        private val tvEtaPill: TextView = itemView.findViewById(R.id.tvEtaPill)
        private val tvRareBadge: TextView = itemView.findViewById(R.id.tvRareBadge)
        private val tvDiscountBadge: TextView = itemView.findViewById(R.id.tvDiscountBadge)
        private val tvStoreBadge: TextView = itemView.findViewById(R.id.tvStoreBadge)
        private val tvVariantMeta: TextView = itemView.findViewById(R.id.tvVariantMeta)
        private val tvName: TextView = itemView.findViewById(R.id.tvCarName)
        private val tvPrice: TextView = itemView.findViewById(R.id.tvCarPrice)
        private val tvMrp: TextView = itemView.findViewById(R.id.tvCarMrp)
        private val btnBuy: Button = itemView.findViewById(R.id.btnBuyNow)

        fun bind(product: StoreProduct, onBuyClick: (StoreProduct) -> Unit) {
            tvName.text = product.name
            tvPrice.text = MultiStoreChecker.formatPrice(product.price)

            val mrpVal = product.mrp
            if (mrpVal != null && mrpVal > product.price) {
                tvMrp.visibility = View.VISIBLE
                tvMrp.text = MultiStoreChecker.formatPrice(mrpVal)
                tvMrp.paintFlags = tvMrp.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                tvMrp.visibility = View.GONE
            }

            val disc = product.discountPercent
            if (disc >= 5) {
                tvDiscountBadge.visibility = View.VISIBLE
                tvDiscountBadge.text = "$disc% OFF"
            } else {
                tvDiscountBadge.visibility = View.GONE
            }

            tvStoreBadge.text = product.store.uppercase()
            when (product.store.lowercase()) {
                "blinkit" -> tvStoreBadge.setTextColor(Color.parseColor("#F8CB46"))
                "firstcry" -> tvStoreBadge.setTextColor(Color.parseColor("#C084FC"))
                "toycra" -> tvStoreBadge.setTextColor(Color.parseColor("#00B4FF"))
                else -> tvStoreBadge.setTextColor(Color.parseColor("#FF5714"))
            }

            tvVariantMeta.text = product.variant.ifBlank {
                if (product.isLocalStore) "Local" else "Pan-India"
            }

            tvEtaPill.text = when (product.status) {
                StockStatus.COMING_SOON -> "COMING SOON"
                StockStatus.OUT_OF_STOCK -> "OUT OF STOCK"
                StockStatus.IN_STOCK -> if (product.etaText.isNotBlank()) "⚡ ${product.etaText}" else "⚡ IN STOCK"
            }

            if (product.isPriorityMatch || product.isRare) {
                tvRareBadge.visibility = View.VISIBLE
                tvRareBadge.text = if (product.isPriorityMatch) "VIP" else "RARE"
            } else {
                tvRareBadge.visibility = View.GONE
            }

            when (product.status) {
                StockStatus.IN_STOCK -> {
                    itemView.alpha = 1.0f
                    btnBuy.setBackgroundResource(R.drawable.btn_blinkit_buy)
                    btnBuy.setTextColor(Color.WHITE)
                    btnBuy.text = if (product.packageName.isNotEmpty()) "OPEN ↗" else "BUY ↗"
                }
                StockStatus.COMING_SOON -> {
                    itemView.alpha = 0.96f
                    btnBuy.setBackgroundResource(R.drawable.btn_coming_soon)
                    btnBuy.setTextColor(Color.WHITE)
                    btnBuy.text = "SOON"
                }
                StockStatus.OUT_OF_STOCK -> {
                    itemView.alpha = 0.64f
                    btnBuy.setBackgroundResource(R.drawable.btn_sold_out)
                    btnBuy.setTextColor(Color.parseColor("#94A3B8"))
                    btnBuy.text = "SOLD"
                }
            }

            if (product.imageUrl.isNotBlank()) {
                ivPhoto.load(product.imageUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_car_placeholder)
                    error(R.drawable.ic_car_placeholder)
                    transformations(RoundedCornersTransformation(14f))
                }
            } else {
                ivPhoto.setImageResource(R.drawable.ic_car_placeholder)
            }

            btnBuy.setOnClickListener { onBuyClick(product) }
            itemView.setOnClickListener { onBuyClick(product) }
        }
    }
}
