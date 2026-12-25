package com.hotwheels.alert

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Uses Android's built-in Chromium WebView to scan JS-protected quick-commerce
 * search pages (Zepto, Swiggy Instamart, BigBasket) with the user's saved location.
 */
class WebStoreScanner(private val webView: WebView) {

    data class ScanTarget(
        val storeName: String,
        val url: String,
        val packageName: String,
        val deepLinkBase: String,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var isScanning = false

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(lat: Double, lon: Double, pincode: String, addressName: String) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.setGeolocationEnabled(true)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        // Inject Swiggy Instamart userLocation cookie (learned from CartRadar)
        val swiggyLoc = URLEncoder.encode(
            JSONObject()
                .put("lat", lat)
                .put("lng", lon)
                .put("address", addressName.ifBlank { "India" })
                .toString(),
            "UTF-8",
        )
        cm.setCookie("https://www.swiggy.com", "userLocation=$swiggyLoc; path=/; domain=.swiggy.com")

        // Inject BigBasket location cookies (learned from CartRadar)
        val latLngB64 = Base64.encodeToString("$lat|$lon".toByteArray(), Base64.NO_WRAP)
        val pin = pincode.ifBlank { "560001" }
        val addrInfoB64 = Base64.encodeToString(
            "$lat|$lon|$addressName|$pin|City|State|India".toByteArray(),
            Base64.NO_WRAP,
        )
        cm.setCookie("https://www.bigbasket.com", "_bb_lat_long=$latLngB64; path=/; domain=.bigbasket.com")
        cm.setCookie("https://www.bigbasket.com", "_bb_addressinfo=$addrInfoB64; path=/; domain=.bigbasket.com")
        cm.flush()

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?,
            ) {
                callback?.invoke(origin, true, false)
            }
        }
    }

    fun scanStores(
        targets: List<ScanTarget>,
        onStoreDone: (storeName: String, products: List<StoreProduct>) -> Unit,
        onAllFinished: () -> Unit,
    ) {
        if (isScanning || targets.isEmpty()) {
            onAllFinished()
            return
        }
        isScanning = true
        scanNext(targets, 0, onStoreDone, onAllFinished)
    }

    private fun scanNext(
        targets: List<ScanTarget>,
        index: Int,
        onStoreDone: (String, List<StoreProduct>) -> Unit,
        onAllFinished: () -> Unit,
    ) {
        if (index >= targets.size) {
            isScanning = false
            onAllFinished()
            return
        }

        val target = targets[index]
        var finishedThis = false
        val timeoutRunnable = Runnable {
            if (!finishedThis) {
                finishedThis = true
                extractFromDom(target) { items ->
                    onStoreDone(target.storeName, items)
                    scanNext(targets, index + 1, onStoreDone, onAllFinished)
                }
            }
        }
        handler.postDelayed(timeoutRunnable, 8500L)

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (finishedThis) return
                handler.postDelayed({
                    if (!finishedThis) {
                        finishedThis = true
                        handler.removeCallbacks(timeoutRunnable)
                        extractFromDom(target) { items ->
                            onStoreDone(target.storeName, items)
                            scanNext(targets, index + 1, onStoreDone, onAllFinished)
                        }
                    }
                }, 2600L)
            }
        }
        webView.loadUrl(target.url)
    }

    private fun extractFromDom(
        target: ScanTarget,
        callback: (List<StoreProduct>) -> Unit,
    ) {
        val js = """
            (function() {
              try {
                var results = [];
                var seen = {};
                var cards = document.querySelectorAll('[data-testid="product-card"], a[href*="/pn/"], a[href*="/pd/"], [class*="ProductCard"], [class*="product-card"], li');
                for (var i = 0; i < cards.length; i++) {
                  var el = cards[i];
                  var txt = (el.innerText || '').trim();
                  if (!txt || txt.length > 350) continue;
                  var low = txt.toLowerCase();
                  if (low.indexOf('hot wheels') === -1 && low.indexOf('hotwheels') === -1) continue;
                  var priceMatch = txt.match(/₹\s*([\d,]+)/);
                  if (!priceMatch) continue;
                  var price = parseFloat(priceMatch[1].replace(/,/g, ''));
                  var img = el.querySelector('img');
                  var imgUrl = img ? (img.src || img.getAttribute('data-src') || '') : '';
                  var anchor = el.tagName === 'A' ? el : el.querySelector('a[href]');
                  var href = anchor ? anchor.getAttribute('href') : '';
                  var lines = txt.split('\n').map(function(s){return s.trim();}).filter(function(s){return s.length > 3 && !s.startsWith('₹') && !s.match(/^\d+%?\s*off/i);});
                  var title = lines.find(function(s){ return s.toLowerCase().indexOf('hot wheels') !== -1 || s.toLowerCase().indexOf('hotwheels') !== -1; }) || lines[0] || 'Hot Wheels';
                  var isOut = low.indexOf('out of stock') !== -1 || low.indexOf('sold out') !== -1 || low.indexOf('notify') !== -1 || low.indexOf('currently unavailable') !== -1;
                  var isSoon = low.indexOf('coming soon') !== -1;
                  var key = title + '|' + price;
                  if (seen[key]) continue;
                  seen[key] = true;
                  results.push({
                    title: title,
                    price: price,
                    img: imgUrl,
                    href: href || '',
                    status: isSoon ? 'COMING_SOON' : (isOut ? 'OUT_OF_STOCK' : 'IN_STOCK')
                  });
                }
                return JSON.stringify(results.slice(0, 24));
              } catch (e) {
                return '[]';
              }
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { rawJson ->
            val list = mutableListOf<StoreProduct>()
            try {
                var clean = rawJson?.trim().orEmpty()
                if (clean.startsWith("\"") && clean.endsWith("\"")) {
                    clean = JSONObject("{\"v\":$clean}").getString("v")
                }
                val arr = JSONArray(clean.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val title = o.getString("title")
                    val price = o.getDouble("price")
                    val href = o.optString("href", "")
                    val fullUrl = when {
                        href.startsWith("http") -> href
                        href.startsWith("/") -> {
                            val base = Uri.parse(target.url)
                            "${base.scheme}://${base.host}$href"
                        }
                        else -> target.url
                    }
                    val status = when (o.optString("status")) {
                        "COMING_SOON" -> StockStatus.COMING_SOON
                        "OUT_OF_STOCK" -> StockStatus.OUT_OF_STOCK
                        else -> StockStatus.IN_STOCK
                    }
                    list.add(
                        StoreProduct(
                            store = target.storeName,
                            id = "${target.storeName}_${title.hashCode()}",
                            name = title,
                            brand = "Hot Wheels",
                            price = price,
                            variant = target.storeName,
                            etaText = target.storeName,
                            status = status,
                            imageUrl = o.optString("img", ""),
                            buyUrl = fullUrl,
                            deepLinkUrl = fullUrl,
                            packageName = target.packageName,
                            isLocalStore = true,
                        ),
                    )
                }
            } catch (_: Exception) {
            }
            callback(list)
        }
    }
}
