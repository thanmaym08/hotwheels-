package com.hotwheels.alert

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.Html
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class BlinkitProduct(
    val id: String,
    val name: String,
    val brand: String,
    val price: Double,
    val inStock: Boolean,
)

data class AlertItem(
    val product: BlinkitProduct,
    val reason: String,
    val previousPrice: Double? = null,
)

object BlinkitChecker {
    private const val CHANNEL_ID = "hotwheels_alerts"
    private const val QUERY = "hot wheels"
    private val PRICE_REGEX = Regex("[\\d,]+(?:\\.\\d+)?")

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun runCheck(context: Context, store: ConfigStore): String {
        val cfg = store.loadConfig()
        val products = fetchBlinkitProducts(cfg.lat, cfg.lon)

        val matched = products.filter { p ->
            val haystack = "${p.brand} ${p.name}".lowercase()
            val isHotWheels = haystack.contains("hot wheels")
            val withinPrice = cfg.maxPrice == null || p.price <= cfg.maxPrice
            val matchesKeywords = cfg.keywords.isEmpty() || cfg.keywords.any { haystack.contains(it) }
            isHotWheels && withinPrice && matchesKeywords
        }.sortedWith(compareByDescending<BlinkitProduct> { it.inStock }.thenBy { it.price })

        store.saveLastProducts(matched)

        val alerts = mutableListOf<AlertItem>()
        for (p in matched) {
            val prev = store.getProductState(p.id)
            val lowest = if (prev == null) p.price else minOf(prev.lowestPrice, p.price)

            if (prev == null) {
                if (p.inStock) {
                    alerts.add(AlertItem(p, "new arrival"))
                }
            } else if (p.inStock && !prev.inStock) {
                alerts.add(AlertItem(p, "back in stock", prev.lastPrice))
            } else if (p.inStock && p.price < prev.lastPrice) {
                val reason = if (p.price < prev.lowestPrice) "new lowest price" else "price drop"
                alerts.add(AlertItem(p, reason, prev.lastPrice))
            }

            store.putProductState(
                p.id,
                ProductState(
                    inStock = p.inStock,
                    lastPrice = p.price,
                    lowestPrice = lowest,
                ),
            )
        }

        val inStockCount = matched.count { it.inStock }
        var telegramNote = ""
        if (alerts.isNotEmpty()) {
            val message = formatTelegramHtml(cfg.addressName, alerts)
            sendLocalNotification(context, cfg.addressName, alerts)
            if (cfg.telegramBotToken.isNotEmpty() && cfg.telegramChatId.isNotEmpty()) {
                try {
                    sendTelegramMessage(cfg.telegramBotToken, cfg.telegramChatId, message)
                } catch (e: Exception) {
                    telegramNote = " (Telegram failed: ${e.message})"
                }
            }
        }

        return "Checked '${cfg.addressName}': ${matched.size} matched ($inStockCount in stock), ${alerts.size} new alert(s).$telegramNote"
    }

    fun sendTestTelegram(token: String, chatId: String) {
        if (token.isBlank() || chatId.isBlank()) {
            throw IllegalArgumentException("Enter both Telegram Bot Token and Chat ID first.")
        }
        sendTelegramMessage(
            token.trim(),
            chatId.trim(),
            "<b>Hot Wheels Alert connected!</b>\nYou will receive Blinkit stock and price drop alerts here.",
        )
    }

    private fun fetchBlinkitProducts(lat: Double, lon: Double): List<BlinkitProduct> {
        val encoded = URLEncoder.encode(QUERY, "UTF-8")
        val url = "https://blinkit.com/v1/layout/search?q=$encoded"
        val body = "{}".toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("lat", lat.toString())
            .header("lon", lon.toString())
            .header("app_client", "consumer_web")
            .header("platform", "desktop_web")
            .header("Referer", "https://blinkit.com/s/?q=$encoded")
            .header("Origin", "https://blinkit.com")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Blinkit returned HTTP ${resp.code}")
            }
            val raw = resp.body?.string() ?: throw IllegalStateException("Empty Blinkit response")
            val json = JSONObject(raw)
            if (!json.optBoolean("is_success", false)) {
                throw IllegalStateException("Blinkit API returned is_success=false")
            }

            val snippets = json.optJSONObject("response")?.optJSONArray("snippets")
                ?: return emptyList()

            val results = mutableListOf<BlinkitProduct>()
            val seen = HashSet<String>()
            for (i in 0 until snippets.length()) {
                val data = snippets.optJSONObject(i)?.optJSONObject("data") ?: continue
                val name = data.optJSONObject("name")?.optString("text")?.trim().orEmpty()
                if (name.isEmpty()) continue

                val id = data.optString("product_id").ifEmpty {
                    data.optJSONObject("identity")?.optString("id").orEmpty()
                }
                if (id.isEmpty() || !seen.add(id)) continue

                val priceText = data.optJSONObject("normal_price")?.optString("text")
                val price = parsePrice(priceText) ?: continue
                val brand = data.optJSONObject("brand_name")?.optString("text")?.trim().orEmpty()
                val inventory = data.optInt("inventory", 0)
                val soldOut = data.optBoolean("is_sold_out", false)
                val state = data.optString("product_state", "").lowercase()
                val inStock = !soldOut && (inventory > 0 || state == "available")

                results.add(
                    BlinkitProduct(
                        id = id,
                        name = name,
                        brand = brand,
                        price = price,
                        inStock = inStock,
                    ),
                )
            }
            return results
        }
    }

    private fun parsePrice(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = PRICE_REGEX.find(raw) ?: return null
        return match.value.replace(",", "").toDoubleOrNull()
    }

    private fun formatPrice(value: Double): String {
        return if (value % 1.0 == 0.0) "₹${value.toInt()}" else "₹${"%.2f".format(value)}"
    }

    fun productUrl(productId: String): String {
        return "https://blinkit.com/prn/-/prid/$productId"
    }

    private fun formatTelegramHtml(addressName: String, alerts: List<AlertItem>): String {
        val sb = StringBuilder()
        val safeAddr = Html.escapeHtml(addressName)
        sb.append("<b>Hot Wheels in stock on Blinkit at ").append(safeAddr)
            .append("! ").append(alerts.size).append(" new</b>\n\n")
        for (item in alerts) {
            val safeName = Html.escapeHtml(item.product.name)
            val link = productUrl(item.product.id)
            val priceStr = formatPrice(item.product.price)
            val detail = if (item.previousPrice != null && item.reason.contains("price")) {
                "${item.reason}, was ${formatPrice(item.previousPrice)}"
            } else {
                item.reason
            }
            sb.append("- <a href=\"").append(link).append("\">").append(safeName).append("</a> <b>")
                .append(priceStr).append("</b> (").append(detail).append(")\n")
        }
        sb.append("\n<a href=\"https://blinkit.com/s/?q=hot%20wheels\">View all on Blinkit</a>")
        return sb.toString()
    }

    private fun sendTelegramMessage(token: String, chatId: String, htmlText: String) {
        val url = "https://api.telegram.org/bot$token/sendMessage"
        val maxLen = 4000
        var start = 0
        while (start < htmlText.length) {
            val end = minOf(start + maxLen, htmlText.length)
            val chunk = htmlText.substring(start, end)
            val payload = JSONObject()
                .put("chat_id", chatId)
                .put("text", chunk)
                .put("parse_mode", "HTML")
                .put("disable_web_page_preview", true)
                .toString()

            val req = Request.Builder()
                .url(url)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty().take(120)
                    throw IllegalStateException("HTTP ${resp.code} $errBody".trim())
                }
            }
            start = end
        }
    }

    private fun sendLocalNotification(context: Context, addressName: String, alerts: List<AlertItem>) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hot Wheels Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            )
            manager.createNotificationChannel(channel)
        }

        val targetUrl = if (alerts.size == 1) {
            productUrl(alerts.first().product.id)
        } else {
            "https://blinkit.com/s/?q=hot%20wheels"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val summary = alerts.joinToString("\n") {
            "${it.product.name} (${formatPrice(it.product.price)})"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Hot Wheels on Blinkit ($addressName): ${alerts.size} new")
            .setContentText(alerts.first().product.name)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(1001, notification)
    }
}
