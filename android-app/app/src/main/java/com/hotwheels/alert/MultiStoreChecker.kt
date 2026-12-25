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
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class AlertItem(
    val product: StoreProduct,
    val reason: String,
    val priorityRank: Int,
    val previousPrice: Double? = null,
)

data class GeocodedLocation(
    val displayName: String,
    val pincode: String,
    val lat: Double,
    val lon: Double,
)

object MultiStoreChecker {
    private const val VIP_CHANNEL_ID = "hotwheels_vip_alerts"
    private const val STD_CHANNEL_ID = "hotwheels_alerts"
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val PRICE_REGEX = Regex("[\\d,]+(?:\\.\\d+)?")

    private val RARE_KEYWORDS = listOf(
        "treasure hunt",
        "super treasure",
        "sth",
        "chase",
        "boulevard",
        "car culture",
        "team transport",
        "rlc",
        "formula 1",
        "f1",
        "ferrari",
        "porsche",
        "skyline",
        "gt-r",
        "gtr",
        "supra",
        "rx-7",
        "rx7",
        "ae86",
        "lamborghini",
        "mclaren",
        "bugatti",
        "pagani",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun runCheck(context: Context, store: ConfigStore): String {
        val cfg = store.loadConfig()
        val fetched = mutableListOf<StoreProduct>()
        val errors = mutableListOf<String>()

        if (cfg.enableBlinkit) {
            try {
                fetched.addAll(fetchBlinkit(cfg.lat, cfg.lon, cfg.priorityKeywords))
            } catch (e: Exception) {
                errors.add("Blinkit: ${e.message}")
            }
        }
        if (cfg.enableFirstCry) {
            try {
                fetched.addAll(fetchFirstCry(cfg.pincode))
            } catch (e: Exception) {
                errors.add("FirstCry: ${e.message}")
            }
        }

        // Preserve latest WebView-scanned items from Zepto / Instamart / BigBasket if running in background
        val previousOtherStores = store.getLastProducts().filter {
            !it.store.equals("Blinkit", ignoreCase = true) &&
                !it.store.equals("FirstCry", ignoreCase = true) &&
                ((it.store.equals("Zepto", true) && cfg.enableZepto) ||
                    (it.store.equals("Instamart", true) && cfg.enableInstamart) ||
                    (it.store.equals("BigBasket", true) && cfg.enableBigBasket))
        }
        fetched.addAll(previousOtherStores)

        return processFetchedProducts(context, store, fetched, errors)
    }

    fun processFetchedProducts(
        context: Context,
        store: ConfigStore,
        fetched: List<StoreProduct>,
        errors: List<String> = emptyList(),
    ): String {
        val cfg = store.loadConfig()
        val deduped = LinkedHashMap<String, StoreProduct>()
        for (p in fetched) {
            deduped["${p.store}:${p.id}"] = p
        }

        val enriched = deduped.values.mapNotNull { p ->
            val haystack = "${p.brand} ${p.name}".lowercase()
            val isHotWheels = haystack.contains("hot wheels") ||
                haystack.contains("hotwheels") ||
                haystack.contains("mattel")
            val withinPrice = cfg.maxPrice == null || p.price <= cfg.maxPrice
            if (!isHotWheels || !withinPrice) return@mapNotNull null

            val isPriority = cfg.priorityKeywords.isNotEmpty() &&
                cfg.priorityKeywords.any { haystack.contains(it) }
            val isRare = cfg.autoDetectRare && RARE_KEYWORDS.any { haystack.contains(it) }

            p.copy(
                isRare = isRare,
                isPriorityMatch = isPriority,
            )
        }.sortedWith(
            compareBy<StoreProduct>(
                { statusSortWeight(it.status) },
                { if (it.isPriorityMatch || it.isRare) 0 else 1 },
                { it.price },
            ),
        )

        if (enriched.isNotEmpty() || errors.isEmpty()) {
            store.saveLastProducts(enriched)
        }

        val alerts = mutableListOf<AlertItem>()
        for (p in enriched) {
            val stateKey = "${p.store}:${p.id}"
            val prev = store.getProductState(stateKey)
            val lowest = if (prev == null) p.price else minOf(prev.lowestPrice, p.price)
            val vipBoost = p.isPriorityMatch || p.isRare

            if (prev == null) {
                when (p.status) {
                    StockStatus.IN_STOCK -> {
                        val rank = if (vipBoost) 0 else 1
                        val label = if (p.isPriorityMatch) "WATCHLIST MATCH" else if (p.isRare) "RARE NEW ARRIVAL" else "NEW ARRIVAL"
                        alerts.add(AlertItem(p, label, rank))
                    }
                    StockStatus.COMING_SOON -> {
                        val rank = if (vipBoost) 0 else 3
                        val label = if (vipBoost) "RARE COMING SOON" else "COMING SOON"
                        alerts.add(AlertItem(p, label, rank))
                    }
                    StockStatus.OUT_OF_STOCK -> Unit
                }
            } else if (p.status == StockStatus.IN_STOCK && prev.status == StockStatus.COMING_SOON) {
                val rank = if (vipBoost) 0 else 2
                val label = if (vipBoost) "RARE COMING SOON -> LIVE!" else "COMING SOON -> LIVE!"
                alerts.add(AlertItem(p, label, rank, prev.lastPrice))
            } else if (p.status == StockStatus.IN_STOCK && prev.status == StockStatus.OUT_OF_STOCK) {
                val rank = if (vipBoost) 0 else 2
                val label = if (vipBoost) "RARE BACK IN STOCK" else "BACK IN STOCK"
                alerts.add(AlertItem(p, label, rank, prev.lastPrice))
            } else if (p.status == StockStatus.COMING_SOON && prev.status == StockStatus.OUT_OF_STOCK) {
                val rank = if (vipBoost) 0 else 3
                val label = if (vipBoost) "RARE COMING SOON" else "COMING SOON"
                alerts.add(AlertItem(p, label, rank))
            } else if (p.status == StockStatus.IN_STOCK && p.price < prev.lastPrice) {
                val reason = if (p.price < prev.lowestPrice) "NEW LOWEST PRICE" else "PRICE DROP"
                val rank = if (vipBoost) 0 else 4
                alerts.add(AlertItem(p, reason, rank, prev.lastPrice))
            } else if (cfg.alertEveryScanOnWatchlist && p.isPriorityMatch && p.status == StockStatus.IN_STOCK) {
                alerts.add(AlertItem(p, "WATCHLIST AVAILABLE", 0))
            }

            store.putProductState(
                stateKey,
                ProductState(
                    status = p.status,
                    lastPrice = p.price,
                    lowestPrice = lowest,
                ),
            )
        }

        val sortedAlerts = alerts.sortedWith(
            compareBy<AlertItem>({ it.priorityRank }, { it.product.price }),
        )

        val inStockCount = enriched.count { it.inStock }
        val comingSoonCount = enriched.count { it.isComingSoon }
        var telegramNote = ""
        if (sortedAlerts.isNotEmpty()) {
            val message = formatTelegramHtml(cfg.addressName, sortedAlerts)
            sendLocalNotification(context, sortedAlerts)
            if (cfg.telegramBotToken.isNotEmpty() && cfg.telegramChatId.isNotEmpty()) {
                try {
                    sendTelegramMessage(cfg.telegramBotToken, cfg.telegramChatId, message)
                } catch (e: Exception) {
                    telegramNote = " | Telegram failed: ${e.message}"
                }
            }
        }

        val errNote = if (errors.isNotEmpty()) " | ${errors.joinToString("; ")}" else ""
        return "${cfg.addressName}: $inStockCount in stock, $comingSoonCount coming soon (${enriched.size} total), ${sortedAlerts.size} alert(s).$errNote$telegramNote"
    }

    private fun statusSortWeight(status: StockStatus): Int {
        return when (status) {
            StockStatus.IN_STOCK -> 0
            StockStatus.COMING_SOON -> 1
            StockStatus.OUT_OF_STOCK -> 2
        }
    }

    fun geocodeIndiaAddress(query: String): GeocodedLocation {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://nominatim.openstreetmap.org/search?format=json&addressdetails=1&countrycodes=in&limit=1&q=$encoded"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "HotWheelsDropRadar/5.0")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Geocoder HTTP ${resp.code}")
            val arr = JSONArray(resp.body?.string() ?: "[]")
            if (arr.length() == 0) throw IllegalArgumentException("Address/PIN not found.")
            val first = arr.getJSONObject(0)
            val addr = first.optJSONObject("address")
            val postcode = addr?.optString("postcode").orEmpty()
            val shortName = addr?.optString("suburb")?.ifEmpty {
                addr.optString("city").ifEmpty { addr.optString("town") }
            }?.ifEmpty { first.optString("name") } ?: query
            return GeocodedLocation(
                displayName = shortName.ifBlank { query },
                pincode = postcode,
                lat = first.getString("lat").toDouble(),
                lon = first.getString("lon").toDouble(),
            )
        }
    }

    fun reverseGeocodeIndia(lat: Double, lon: Double): GeocodedLocation {
        val url = "https://nominatim.openstreetmap.org/reverse?format=json&addressdetails=1&lat=$lat&lon=$lon"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "HotWheelsDropRadar/5.0")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Reverse geocoder HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string() ?: "{}")
            val addr = obj.optJSONObject("address")
            val postcode = addr?.optString("postcode").orEmpty()
            val shortName = addr?.optString("suburb")?.ifEmpty {
                addr.optString("city").ifEmpty { addr.optString("town") }
            }?.ifEmpty { "Current Location" } ?: "Current Location"
            return GeocodedLocation(
                displayName = shortName,
                pincode = postcode,
                lat = lat,
                lon = lon,
            )
        }
    }

    fun sendTestTelegram(token: String, chatId: String) {
        if (token.isBlank() || chatId.isBlank()) {
            throw IllegalArgumentException("Enter both Telegram Bot Token and Chat ID first.")
        }
        sendTelegramMessage(
            token.trim(),
            chatId.trim(),
            "<b>Hot Wheels Race Radar connected!</b>\nVIP rare alerts, specific watchlist cars &amp; coming soon drops will land here.",
        )
    }

    fun fetchBlinkit(
        lat: Double,
        lon: Double,
        watchlistKeywords: List<String> = emptyList(),
    ): List<StoreProduct> {
        val results = mutableListOf<StoreProduct>()
        val seen = HashSet<String>()

        // 1. Scan full Blinkit Hot Wheels catalog (up to 6 pages to catch both old & new cars)
        fetchBlinkitQuery("hot wheels", lat, lon, maxPages = 6, seen = seen, out = results)

        // 2. Also directly query specific Watchlist cars so targeted castings are never buried
        for (kw in watchlistKeywords.take(4)) {
            val clean = kw.trim()
            if (clean.length >= 2) {
                fetchBlinkitQuery("hot wheels $clean", lat, lon, maxPages = 1, seen = seen, out = results)
            }
        }
        return results
    }

    private fun fetchBlinkitQuery(
        query: String,
        lat: Double,
        lon: Double,
        maxPages: Int,
        seen: HashSet<String>,
        out: MutableList<StoreProduct>,
    ) {
        val encoded = URLEncoder.encode(query, "UTF-8")
        var nextUrl: String? = "/v1/layout/search?q=$encoded"
        var pageCount = 0

        while (nextUrl != null && pageCount < maxPages) {
            pageCount++
            val fullUrl = if (nextUrl.startsWith("http")) nextUrl else "https://blinkit.com$nextUrl"
            val body = "{}".toRequestBody("application/json".toMediaType())

            val req = Request.Builder()
                .url(fullUrl)
                .post(body)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("User-Agent", MOBILE_UA)
                .header("lat", lat.toString())
                .header("lon", lon.toString())
                .header("cur_lat", lat.toString())
                .header("cur_lon", lon.toString())
                .header("app_client", "consumer_web")
                .header("platform", "desktop_web")
                .header("Referer", "https://blinkit.com/s/?q=$encoded")
                .header("Origin", "https://blinkit.com")
                .build()

            var nextPageCandidate: String? = null
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val raw = resp.body?.string() ?: throw IllegalStateException("Empty response")
                val json = JSONObject(raw)
                if (!json.optBoolean("is_success", false)) {
                    throw IllegalStateException("API is_success=false")
                }

                val responseObj = json.optJSONObject("response") ?: return
                val snippets = responseObj.optJSONArray("snippets") ?: return
                nextPageCandidate = responseObj.optJSONObject("pagination")
                    ?.optString("next_url")
                    ?.takeIf { it.isNotBlank() }

                val candidateNodes = mutableListOf<JSONObject>()
                collectProductObjects(snippets, candidateNodes)

                for (data in candidateNodes) {
                    val name = data.optJSONObject("name")?.optString("text")?.trim().orEmpty()
                    if (name.isEmpty()) continue

                    val id = data.optString("product_id").ifEmpty {
                        data.optJSONObject("identity")?.optString("id").orEmpty()
                    }
                    if (id.isEmpty() || !seen.add(id)) continue

                    val priceText = data.optJSONObject("normal_price")?.optString("text")
                    val price = parsePrice(priceText) ?: continue
                    val mrp = parsePrice(data.optJSONObject("mrp")?.optString("text"))
                    val variant = data.optJSONObject("variant")?.optString("text")?.trim().orEmpty()
                    val brand = data.optJSONObject("brand_name")?.optString("text")?.trim().orEmpty()
                    val imageUrl = data.optJSONObject("image")?.optString("url")?.trim().orEmpty()

                    val inventory = data.optInt("inventory", 0)
                    val soldOut = data.optBoolean("is_sold_out", false)
                    val state = data.optString("product_state", "").lowercase()
                    val maxCount = data.optJSONObject("stepper_data_v2")?.optInt("max_count", inventory) ?: inventory
                    val unavailQty = data.optJSONObject("atc_action")
                        ?.optJSONObject("add_to_cart")
                        ?.optJSONObject("cart_item")
                        ?.optInt("unavailable_quantity", 0) ?: 0

                    val badgeEta = data.optJSONArray("product_badges")
                        ?.optJSONObject(0)
                        ?.optJSONObject("text_data")
                        ?.optString("text")
                        ?.trim()
                        .orEmpty()
                    val ctaStyle = data.optJSONObject("cta")?.optString("style")?.lowercase().orEmpty()
                    val badgesRaw = data.optJSONArray("product_badges")?.toString()?.lowercase().orEmpty()
                    val overlayRaw = data.optString("overlay_text", "").lowercase()
                    val hasComingSoonHint = state == "coming_soon" ||
                        state == "upcoming" ||
                        state == "notify_me" ||
                        ctaStyle.contains("notify") ||
                        ctaStyle.contains("coming") ||
                        badgesRaw.contains("coming soon") ||
                        overlayRaw.contains("coming soon")

                    val etaDisplay = when {
                        badgeEta.equals("earliest", ignoreCase = true) -> "12 mins"
                        badgeEta.isNotBlank() -> badgeEta
                        else -> "Blinkit"
                    }

                    val status = when {
                        hasComingSoonHint -> StockStatus.COMING_SOON
                        state == "available" && !soldOut && inventory > 0 && maxCount > 0 && unavailQty == 0 ->
                            StockStatus.IN_STOCK
                        else ->
                            StockStatus.OUT_OF_STOCK
                    }

                    val deepLink = data.optJSONObject("click_action")
                        ?.optJSONObject("blinkit_deeplink")
                        ?.optString("url")
                        ?.trim()
                        ?.ifEmpty { "grofers://pdp?product_id=$id" }
                        ?: "grofers://pdp?product_id=$id"

                    out.add(
                        StoreProduct(
                            store = "Blinkit",
                            id = id,
                            name = name,
                            brand = brand,
                            price = price,
                            mrp = mrp,
                            variant = variant,
                            etaText = etaDisplay,
                            status = status,
                            imageUrl = imageUrl,
                            buyUrl = "https://blinkit.com/prn/-/prid/$id",
                            deepLinkUrl = deepLink,
                            packageName = "com.grofers.customerapp",
                            isLocalStore = true,
                        ),
                    )
                }
            }
            nextUrl = nextPageCandidate
        }
    }

    fun fetchFirstCry(pincode: String): List<StoreProduct> {
        val urls = listOf(
            "https://www.firstcry.com/hotwheels/5/0/113?sort=NewArrival&q=ard-hot%20wheels",
            "https://www.firstcry.com/search?q=hot%20wheels",
        )
        val results = mutableListOf<StoreProduct>()
        val seen = HashSet<String>()

        for (url in urls) {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")

            if (pincode.isNotBlank()) {
                reqBuilder.header("Cookie", "globalPincode=$pincode;")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val htmlStr = resp.body?.string() ?: return@use
                val blocks = htmlStr.split("class=\"list_block")
                for (b in blocks.drop(1)) {
                    val headerChunk = b.take(160)
                    val isOut = headerChunk.contains("data-outstock=\"true\"")
                    val pidMatch = Regex("listingpg-(\\d+)").find(b) ?: continue
                    val pid = pidMatch.groupValues[1]
                    if (!seen.add(pid)) continue

                    val titleMatch = Regex("aria-label=\"([^\"]+)\"").find(b) ?: continue
                    val title = Html.fromHtml(titleMatch.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString().trim()

                    val saleMatch = Regex("aria-label=\"Sale price RS ([\\d.,]+)\"").find(b)
                    val regMatch = Regex("aria-label=\"Regular price RS ([\\d.,]+)\"").find(b)
                    val price = parsePrice(saleMatch?.groupValues?.get(1) ?: regMatch?.groupValues?.get(1)) ?: continue
                    val mrp = parsePrice(regMatch?.groupValues?.get(1))

                    val hrefMatch = Regex("href='([^']*product-detail[^']*)'").find(b)
                        ?: Regex("href=\"([^\"]*product-detail[^\"]*)\"").find(b)
                    var buyUrl = hrefMatch?.groupValues?.get(1)?.trim()
                        ?: "https://www.firstcry.com/search?q=hot%20wheels"
                    if (buyUrl.startsWith("//")) buyUrl = "https:$buyUrl"

                    val imgMatch = Regex("<img[^>]+src=\"([^\"]+)\"").find(b)
                    var imgUrl = imgMatch?.groupValues?.get(1)?.trim().orEmpty()
                    if (imgUrl.startsWith("//")) imgUrl = "https:$imgUrl"

                    val lowerTitle = title.lowercase()
                    val status = when {
                        !isOut -> StockStatus.IN_STOCK
                        lowerTitle.contains("coming soon") || b.contains("Coming Soon", ignoreCase = true) || b.contains("Notify Me", ignoreCase = true) ->
                            StockStatus.COMING_SOON
                        else -> StockStatus.OUT_OF_STOCK
                    }

                    val etaLabel = if (pincode.isNotBlank()) "PIN $pincode" else "FirstCry"
                    results.add(
                        StoreProduct(
                            store = "FirstCry",
                            id = pid,
                            name = title,
                            brand = "Hot Wheels",
                            price = price,
                            mrp = mrp,
                            variant = "1 pc",
                            etaText = etaLabel,
                            status = status,
                            imageUrl = imgUrl,
                            buyUrl = buyUrl,
                            deepLinkUrl = buyUrl,
                            packageName = "fc.admin.fcp",
                            isLocalStore = true,
                        ),
                    )
                }
            }
        }
        return results
    }

    private fun collectProductObjects(node: Any?, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                if (node.has("name") && node.optJSONObject("name") != null && node.has("product_id")) {
                    out.add(node)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    collectProductObjects(node.opt(key), out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectProductObjects(node.opt(i), out)
                }
            }
        }
    }

    fun parsePrice(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = PRICE_REGEX.find(raw) ?: return null
        return match.value.replace(",", "").toDoubleOrNull()
    }

    fun formatPrice(value: Double): String {
        return if (value % 1.0 == 0.0) "₹${value.toInt()}" else "₹${"%.2f".format(value)}"
    }

    private fun formatTelegramHtml(addressName: String, alerts: List<AlertItem>): String {
        val sb = StringBuilder()
        val safeAddr = Html.escapeHtml(addressName)
        sb.append("<b>HOT WHEELS DROP RADAR (").append(safeAddr)
            .append(") — ").append(alerts.size).append(" alert(s)</b>\n\n")
        for (item in alerts) {
            val p = item.product
            val safeName = Html.escapeHtml(p.name)
            val priceStr = formatPrice(p.price)
            val detail = if (item.previousPrice != null && item.reason.contains("PRICE")) {
                "${item.reason}, was ${formatPrice(item.previousPrice)}"
            } else {
                item.reason
            }
            sb.append("• [<b>").append(Html.escapeHtml(p.store)).append("</b>] ")
                .append("<a href=\"").append(p.buyUrl).append("\">").append(safeName).append("</a> ")
                .append("<b>").append(priceStr).append("</b> — <i>").append(detail).append("</i>\n")
        }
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

    fun launchStoreProduct(context: Context, product: StoreProduct) {
        if (product.packageName.isNotEmpty()) {
            val candidates = listOfNotNull(
                product.deepLinkUrl.takeIf { it.isNotBlank() },
                product.buyUrl.takeIf { it.isNotBlank() },
            )
            for (uriStr in candidates) {
                try {
                    val nativeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
                        setPackage(product.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(nativeIntent)
                    return
                } catch (_: Exception) {
                }
            }
        }
        val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(product.buyUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
    }

    private fun sendLocalNotification(context: Context, alerts: List<AlertItem>) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val vipChannel = NotificationChannel(
                VIP_CHANNEL_ID,
                "Rare, Watchlist & Coming Soon Drops",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                enableVibration(true)
            }
            val stdChannel = NotificationChannel(
                STD_CHANNEL_ID,
                "General Stock & Price Alerts",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            manager.createNotificationChannel(vipChannel)
            manager.createNotificationChannel(stdChannel)
        }

        val topAlert = alerts.first()
        val first = topAlert.product
        val isVip = topAlert.priorityRank <= 2
        val channelId = if (isVip) VIP_CHANNEL_ID else STD_CHANNEL_ID

        val targetUri = Uri.parse(first.deepLinkUrl.ifBlank { first.buyUrl })
        val intent = Intent(Intent.ACTION_VIEW, targetUri).apply {
            if (first.packageName.isNotEmpty()) setPackage(first.packageName)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            1002,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val summary = alerts.joinToString("\n") {
            "[${it.product.store}] ${it.reason}: ${it.product.name} (${formatPrice(it.product.price)})"
        }

        val titlePrefix = if (topAlert.priorityRank == 0) "RARE / WATCHLIST DROP" else "Hot Wheels Drop"
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_car_placeholder)
            .setContentTitle("$titlePrefix (${alerts.size})")
            .setContentText("[${first.store}] ${first.name} — ${formatPrice(first.price)}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setPriority(if (isVip) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(1001, notification)
    }
}
