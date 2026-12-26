package com.hotwheels.alert

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class StockStatus {
    IN_STOCK,
    COMING_SOON,
    OUT_OF_STOCK,
}

data class StoreProduct(
    val store: String,
    val id: String,
    val name: String,
    val brand: String,
    val price: Double,
    val mrp: Double? = null,
    val variant: String = "",
    val etaText: String = "",
    val status: StockStatus,
    val imageUrl: String,
    val buyUrl: String,
    val deepLinkUrl: String = "",
    val packageName: String = "",
    val isRare: Boolean = false,
    val isPriorityMatch: Boolean = false,
    val isLocalStore: Boolean = true,
) {
    val inStock: Boolean get() = status == StockStatus.IN_STOCK
    val isComingSoon: Boolean get() = status == StockStatus.COMING_SOON

    val discountPercent: Int
        get() {
            val m = mrp ?: return 0
            if (m <= price || m <= 0.0) return 0
            return (((m - price) / m) * 100.0).toInt()
        }
}

data class AppConfig(
    val addressName: String,
    val pincode: String,
    val lat: Double,
    val lon: Double,
    val intervalMinutes: Long,
    val activeHoursEnabled: Boolean,
    val startHour: Int,
    val endHour: Int,
    val maxPrice: Double?,
    val priorityKeywords: List<String>,
    val autoDetectRare: Boolean,
    val alertEveryScanOnWatchlist: Boolean,
    val telegramBotToken: String,
    val telegramChatId: String,
    val scheduleEnabled: Boolean,
    val enableBlinkit: Boolean,
    val enableZepto: Boolean,
    val enableInstamart: Boolean,
    val enableBigBasket: Boolean,
    val enableFirstCry: Boolean,
)

data class ProductState(
    val status: StockStatus,
    val lastPrice: Double,
    val lowestPrice: Double,
)

class ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("hotwheels_prefs", Context.MODE_PRIVATE)
    private val statePrefs = context.getSharedPreferences("hotwheels_state", Context.MODE_PRIVATE)

    fun loadConfig(): AppConfig {
        val maxPriceStr = prefs.getString("max_price", "")?.trim().orEmpty()
        val kwRaw = prefs.getString("priority_keywords", "")?.trim().orEmpty()
        val keywords = if (kwRaw.isEmpty()) {
            emptyList()
        } else {
            kwRaw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        }

        return AppConfig(
            addressName = prefs.getString("address_name", "Set Your Location") ?: "Set Your Location",
            pincode = prefs.getString("pincode", "110001")?.trim().orEmpty(),
            lat = prefs.getString("lat", "28.6139")?.toDoubleOrNull() ?: 28.6139,
            lon = prefs.getString("lon", "77.2090")?.toDoubleOrNull() ?: 77.2090,
            intervalMinutes = prefs.getLong("interval_minutes", 5L).coerceAtLeast(1L),
            activeHoursEnabled = prefs.getBoolean("active_hours_enabled", true),
            startHour = prefs.getInt("start_hour", 7).coerceIn(0, 23),
            endHour = prefs.getInt("end_hour", 23).coerceIn(0, 23),
            maxPrice = maxPriceStr.toDoubleOrNull(),
            priorityKeywords = keywords,
            autoDetectRare = prefs.getBoolean("auto_detect_rare", true),
            alertEveryScanOnWatchlist = prefs.getBoolean("alert_every_scan_watchlist", false),
            telegramBotToken = prefs.getString("telegram_bot_token", "")?.trim().orEmpty(),
            telegramChatId = prefs.getString("telegram_chat_id", "")?.trim().orEmpty(),
            scheduleEnabled = prefs.getBoolean("schedule_enabled", false),
            enableBlinkit = prefs.getBoolean("enable_blinkit", true),
            enableZepto = prefs.getBoolean("enable_zepto", true),
            enableInstamart = prefs.getBoolean("enable_instamart", true),
            enableBigBasket = prefs.getBoolean("enable_bigbasket", true),
            enableFirstCry = prefs.getBoolean("enable_firstcry", true),
        )
    }

    fun hasUserSetLocation(): Boolean {
        return prefs.getBoolean("user_set_location", false)
    }

    fun saveConfig(
        addressName: String,
        pincode: String,
        lat: String,
        lon: String,
        intervalMinutes: Long,
        activeHoursEnabled: Boolean,
        startHour: Int,
        endHour: Int,
        maxPrice: String,
        priorityKeywords: String,
        autoDetectRare: Boolean,
        alertEveryScanOnWatchlist: Boolean,
        telegramBotToken: String,
        telegramChatId: String,
        scheduleEnabled: Boolean,
        enableBlinkit: Boolean,
        enableZepto: Boolean,
        enableInstamart: Boolean,
        enableBigBasket: Boolean,
        enableFirstCry: Boolean,
    ) {
        val oldLat = prefs.getString("lat", "")
        val oldLon = prefs.getString("lon", "")
        val oldPin = prefs.getString("pincode", "")
        val newLat = lat.trim()
        val newLon = lon.trim()
        val newPin = pincode.trim()

        val locationChanged = oldLat != newLat || oldLon != newLon || oldPin != newPin
        val editor = prefs.edit()
            .putBoolean("user_set_location", true)
            .putString("address_name", addressName.trim().ifEmpty { "Saved Location" })
            .putString("pincode", newPin)
            .putString("lat", newLat)
            .putString("lon", newLon)
            .putLong("interval_minutes", intervalMinutes.coerceAtLeast(1L))
            .putBoolean("active_hours_enabled", activeHoursEnabled)
            .putInt("start_hour", startHour.coerceIn(0, 23))
            .putInt("end_hour", endHour.coerceIn(0, 23))
            .putString("max_price", maxPrice.trim())
            .putString("priority_keywords", priorityKeywords.trim())
            .putBoolean("auto_detect_rare", autoDetectRare)
            .putBoolean("alert_every_scan_watchlist", alertEveryScanOnWatchlist)
            .putString("telegram_bot_token", telegramBotToken.trim())
            .putString("telegram_chat_id", telegramChatId.trim())
            .putBoolean("schedule_enabled", scheduleEnabled)
            .putBoolean("enable_blinkit", enableBlinkit)
            .putBoolean("enable_zepto", enableZepto)
            .putBoolean("enable_instamart", enableInstamart)
            .putBoolean("enable_bigbasket", enableBigBasket)
            .putBoolean("enable_firstcry", enableFirstCry)

        if (locationChanged) {
            editor.remove("last_products_json")
            editor.putString("last_status", "Location updated. Scanning fresh local stock...")
        }
        editor.apply()
    }

    fun updateLocationQuick(addressName: String, pincode: String, lat: Double, lon: Double) {
        prefs.edit()
            .putBoolean("user_set_location", true)
            .putString("address_name", addressName.trim().ifEmpty { "Saved Location" })
            .putString("pincode", pincode.trim())
            .putString("lat", String.format(Locale.US, "%.6f", lat))
            .putString("lon", String.format(Locale.US, "%.6f", lon))
            .remove("last_products_json")
            .putString("last_status", "Location updated to $addressName. Scanning...")
            .apply()
    }

    fun setScheduleEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("schedule_enabled", enabled).apply()
    }

    fun saveLastStatus(status: String) {
        prefs.edit().putString("last_status", status).apply()
    }

    fun getLastStatus(): String {
        val def = "Tap 'Scan' to check Blinkit, Zepto, Instamart, BigBasket & FirstCry."
        return prefs.getString("last_status", def) ?: def
    }

    fun saveLastProducts(products: List<StoreProduct>) {
        val arr = JSONArray()
        for (p in products) {
            val obj = JSONObject()
                .put("store", p.store)
                .put("id", p.id)
                .put("name", p.name)
                .put("brand", p.brand)
                .put("price", p.price)
                .put("variant", p.variant)
                .put("eta_text", p.etaText)
                .put("status", p.status.name)
                .put("image_url", p.imageUrl)
                .put("buy_url", p.buyUrl)
                .put("deep_link_url", p.deepLinkUrl)
                .put("package_name", p.packageName)
                .put("is_rare", p.isRare)
                .put("is_priority", p.isPriorityMatch)
                .put("is_local", p.isLocalStore)
            if (p.mrp != null) {
                obj.put("mrp", p.mrp)
            }
            arr.put(obj)
        }
        prefs.edit().putString("last_products_json", arr.toString()).apply()
    }

    fun getLastProducts(): List<StoreProduct> {
        val raw = prefs.getString("last_products_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<StoreProduct>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val statusName = obj.optString("status", StockStatus.OUT_OF_STOCK.name)
                val parsedStatus = try {
                    StockStatus.valueOf(statusName)
                } catch (_: Exception) {
                    if (obj.optBoolean("in_stock", false)) StockStatus.IN_STOCK else StockStatus.OUT_OF_STOCK
                }
                val mrpVal = if (obj.has("mrp")) obj.optDouble("mrp") else null
                list.add(
                    StoreProduct(
                        store = obj.optString("store", "Blinkit"),
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        brand = obj.optString("brand", "Hot Wheels"),
                        price = obj.getDouble("price"),
                        mrp = mrpVal,
                        variant = obj.optString("variant", ""),
                        etaText = obj.optString("eta_text", ""),
                        status = parsedStatus,
                        imageUrl = obj.optString("image_url", ""),
                        buyUrl = obj.optString("buy_url", "https://blinkit.com/s/?q=hot%20wheels"),
                        deepLinkUrl = obj.optString("deep_link_url", ""),
                        packageName = obj.optString("package_name", ""),
                        isRare = obj.optBoolean("is_rare", false),
                        isPriorityMatch = obj.optBoolean("is_priority", false),
                        isLocalStore = obj.optBoolean("is_local", true),
                    ),
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getProductState(stateKey: String): ProductState? {
        val raw = statePrefs.getString(stateKey, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val statusStr = obj.optString("status", "")
            val status = if (statusStr.isNotEmpty()) {
                StockStatus.valueOf(statusStr)
            } else {
                if (obj.optBoolean("in_stock", false)) StockStatus.IN_STOCK else StockStatus.OUT_OF_STOCK
            }
            ProductState(
                status = status,
                lastPrice = obj.getDouble("last_price"),
                lowestPrice = obj.getDouble("lowest_price"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun putProductState(stateKey: String, state: ProductState) {
        val obj = JSONObject()
            .put("status", state.status.name)
            .put("last_price", state.lastPrice)
            .put("lowest_price", state.lowestPrice)
        statePrefs.edit().putString(stateKey, obj.toString()).apply()
    }
}
