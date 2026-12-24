package com.hotwheels.alert

import android.content.Context
import org.json.JSONObject

data class AppConfig(
    val addressName: String,
    val lat: Double,
    val lon: Double,
    val intervalMinutes: Long,
    val activeHoursEnabled: Boolean,
    val startHour: Int,
    val endHour: Int,
    val maxPrice: Double?,
    val keywords: List<String>,
    val telegramBotToken: String,
    val telegramChatId: String,
    val scheduleEnabled: Boolean,
)

data class ProductState(
    val inStock: Boolean,
    val lastPrice: Double,
    val lowestPrice: Double,
)

class ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("hotwheels_prefs", Context.MODE_PRIVATE)
    private val statePrefs = context.getSharedPreferences("hotwheels_state", Context.MODE_PRIVATE)

    fun loadConfig(): AppConfig {
        val maxPriceStr = prefs.getString("max_price", "")?.trim().orEmpty()
        val keywordsRaw = prefs.getString("keywords", "")?.trim().orEmpty()
        val keywords = if (keywordsRaw.isEmpty()) {
            emptyList()
        } else {
            keywordsRaw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        }

        return AppConfig(
            addressName = prefs.getString("address_name", "Home") ?: "Home",
            lat = prefs.getString("lat", "28.6139")?.toDoubleOrNull() ?: 28.6139,
            lon = prefs.getString("lon", "77.2090")?.toDoubleOrNull() ?: 77.2090,
            intervalMinutes = prefs.getLong("interval_minutes", 30L).coerceAtLeast(15L),
            activeHoursEnabled = prefs.getBoolean("active_hours_enabled", true),
            startHour = prefs.getInt("start_hour", 7).coerceIn(0, 23),
            endHour = prefs.getInt("end_hour", 23).coerceIn(0, 23),
            maxPrice = maxPriceStr.toDoubleOrNull(),
            keywords = keywords,
            telegramBotToken = prefs.getString("telegram_bot_token", "")?.trim().orEmpty(),
            telegramChatId = prefs.getString("telegram_chat_id", "")?.trim().orEmpty(),
            scheduleEnabled = prefs.getBoolean("schedule_enabled", false),
        )
    }

    fun saveConfig(
        addressName: String,
        lat: String,
        lon: String,
        intervalMinutes: Long,
        activeHoursEnabled: Boolean,
        startHour: Int,
        endHour: Int,
        maxPrice: String,
        keywords: String,
        telegramBotToken: String,
        telegramChatId: String,
        scheduleEnabled: Boolean,
    ) {
        prefs.edit()
            .putString("address_name", addressName.trim().ifEmpty { "Home" })
            .putString("lat", lat.trim())
            .putString("lon", lon.trim())
            .putLong("interval_minutes", intervalMinutes.coerceAtLeast(15L))
            .putBoolean("active_hours_enabled", activeHoursEnabled)
            .putInt("start_hour", startHour.coerceIn(0, 23))
            .putInt("end_hour", endHour.coerceIn(0, 23))
            .putString("max_price", maxPrice.trim())
            .putString("keywords", keywords.trim())
            .putString("telegram_bot_token", telegramBotToken.trim())
            .putString("telegram_chat_id", telegramChatId.trim())
            .putBoolean("schedule_enabled", scheduleEnabled)
            .apply()
    }

    fun setScheduleEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("schedule_enabled", enabled).apply()
    }

    fun saveLastStatus(status: String) {
        prefs.edit().putString("last_status", status).apply()
    }

    fun getLastStatus(): String {
        return prefs.getString("last_status", "Not run yet.") ?: "Not run yet."
    }

    fun saveLastProducts(products: List<BlinkitProduct>) {
        val arr = org.json.JSONArray()
        for (p in products) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("brand", p.brand)
                    .put("price", p.price)
                    .put("in_stock", p.inStock),
            )
        }
        prefs.edit().putString("last_products_json", arr.toString()).apply()
    }

    fun getLastProducts(): List<BlinkitProduct> {
        val raw = prefs.getString("last_products_json", null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val list = mutableListOf<BlinkitProduct>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    BlinkitProduct(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        brand = obj.optString("brand", "Hot Wheels"),
                        price = obj.getDouble("price"),
                        inStock = obj.getBoolean("in_stock"),
                    ),
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getProductState(productId: String): ProductState? {
        val raw = statePrefs.getString(productId, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            ProductState(
                inStock = obj.getBoolean("in_stock"),
                lastPrice = obj.getDouble("last_price"),
                lowestPrice = obj.getDouble("lowest_price"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun putProductState(productId: String, state: ProductState) {
        val obj = JSONObject()
            .put("in_stock", state.inStock)
            .put("last_price", state.lastPrice)
            .put("lowest_price", state.lowestPrice)
        statePrefs.edit().putString(productId, obj.toString()).apply()
    }
}
