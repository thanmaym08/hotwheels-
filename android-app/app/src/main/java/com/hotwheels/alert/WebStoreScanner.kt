package com.hotwheels.alert

import android.annotation.SuppressLint
import android.graphics.Bitmap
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
import java.util.Locale

/**
 * Uses Android's built-in Chromium WebView to scan JS-protected quick-commerce
 * search pages (Zepto, Swiggy Instamart, BigBasket) with the user's saved location.
 * Handles AWS WAF JS challenges via smart DOM polling and button-level stock inspection.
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
    private var savedLat: Double = 28.6139
    private var savedLon: Double = 77.2090
    private var savedPincode: String = "110001"
    private var savedAddress: String = "India"

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(lat: Double, lon: Double, pincode: String, addressName: String) {
        savedLat = lat
        savedLon = lon
        savedPincode = pincode.ifBlank { "560001" }
        savedAddress = addressName.ifBlank { "India" }

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.setGeolocationEnabled(true)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        val latStr = String.format(Locale.US, "%.6f", lat)
        val lonStr = String.format(Locale.US, "%.6f", lon)

        // Swiggy Instamart userLocation cookie (%20 instead of + so JS decodeURIComponent reads spaces cleanly)
        val swiggyLoc = URLEncoder.encode(
            JSONObject()
                .put("lat", lat)
                .put("lng", lon)
                .put("address", savedAddress)
                .put("annotation", savedAddress)
                .toString(),
            "UTF-8",
        ).replace("+", "%20")
        cm.setCookie("https://www.swiggy.com", "userLocation=$swiggyLoc; path=/; domain=.swiggy.com")

        // BigBasket location cookies
        val latLngB64 = Base64.encodeToString("$latStr|$lonStr".toByteArray(), Base64.NO_WRAP)
        val addrInfoB64 = Base64.encodeToString(
            "$latStr|$lonStr|$savedAddress|$savedPincode|City|State|India".toByteArray(),
            Base64.NO_WRAP,
        )
        cm.setCookie("https://www.bigbasket.com", "_bb_lat_long=$latLngB64; path=/; domain=.bigbasket.com")
        cm.setCookie("https://www.bigbasket.com", "_bb_addressinfo=$addrInfoB64; path=/; domain=.bigbasket.com")
        cm.setCookie("https://www.bigbasket.com", "_bb_pin=$savedPincode; path=/; domain=.bigbasket.com")

        // Zepto location cookies (paired with localStorage + navigator.geolocation shim on load)
        val zeptoLoc = URLEncoder.encode(
            JSONObject()
                .put("latitude", lat)
                .put("longitude", lon)
                .put("pincode", savedPincode)
                .put("formattedAddress", savedAddress)
                .toString(),
            "UTF-8",
        ).replace("+", "%20")
        cm.setCookie("https://www.zeptonow.com", "user_position=$zeptoLoc; path=/; domain=.zeptonow.com")
        cm.setCookie("https://www.zeptonow.com", "latitude=$latStr; path=/; domain=.zeptonow.com")
        cm.setCookie("https://www.zeptonow.com", "longitude=$lonStr; path=/; domain=.zeptonow.com")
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

    private fun injectLocationShim() {
        val addrEsc = JSONObject.quote(savedAddress)
        val pinEsc = JSONObject.quote(savedPincode)
        val jsShim = """
            (function() {
              try {
                var lat = $savedLat, lon = $savedLon;
                var fakePos = {
                  coords: { latitude: lat, longitude: lon, accuracy: 25, altitude: null, altitudeAccuracy: null, heading: null, speed: null },
                  timestamp: Date.now()
                };
                if (navigator.geolocation) {
                  navigator.geolocation.getCurrentPosition = function(ok) { if (ok) ok(fakePos); };
                  navigator.geolocation.watchPosition = function(ok) { if (ok) ok(fakePos); return 1; };
                }
                if (window.location && window.location.host.indexOf('zeptonow') !== -1 && window.localStorage) {
                  var posObj = { coords: { latitude: lat, longitude: lon }, latitude: lat, longitude: lon, pincode: $pinEsc, formattedAddress: $addrEsc };
                  localStorage.setItem('user-position', JSON.stringify(posObj));
                  localStorage.setItem('latitude', String(lat));
                  localStorage.setItem('longitude', String(lon));
                }
              } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(jsShim, null)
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
        var pageFinishedOnce = false
        val startedAtMs = System.currentTimeMillis()
        val maxWaitMs = 12500L
        var scrolledOnce = false

        fun completeTarget(items: List<StoreProduct>) {
            if (finishedThis) return
            finishedThis = true
            handler.removeCallbacksAndMessages(null)
            onStoreDone(target.storeName, items)
            scanNext(targets, index + 1, onStoreDone, onAllFinished)
        }

        // Poll DOM cleanly so AWS WAF 202 challenges + React hydration finish before extracting
        val pollRunnable = object : Runnable {
            override fun run() {
                if (finishedThis) return
                val elapsed = System.currentTimeMillis() - startedAtMs
                if (!scrolledOnce && elapsed > 2000L && pageFinishedOnce) {
                    scrolledOnce = true
                    webView.evaluateJavascript("window.scrollBy(0, 450);", null)
                }
                extractFromDom(target) { items ->
                    if (finishedThis) return@extractFromDom
                    if (items.isNotEmpty() || elapsed >= maxWaitMs) {
                        if (items.isNotEmpty() && elapsed < maxWaitMs - 1000L) {
                            // Give React 900ms extra settle window to hydrate remaining product cards cleanly
                            handler.postDelayed({
                                if (!finishedThis) {
                                    extractFromDom(target) { settled ->
                                        completeTarget(if (settled.size >= items.size) settled else items)
                                    }
                                }
                            }, 900L)
                        } else {
                            completeTarget(items)
                        }
                    } else {
                        handler.postDelayed(this, 850L)
                    }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                injectLocationShim()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageFinishedOnce = true
                injectLocationShim()
            }
        }

        handler.postDelayed(pollRunnable, 1600L)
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
                  if (!txt || txt.length > 360) continue;
                  var low = txt.toLowerCase();
                  if (low.indexOf('hot wheels') === -1 && low.indexOf('hotwheels') === -1) continue;
                  // Skip outer list wrappers that enclose multiple product prices
                  var priceMatches = txt.match(/₹\s*[\d,]+/g);
                  if (!priceMatches) continue;
                  if (el.tagName === 'LI' && priceMatches.length > 2) continue;

                  var price = parseFloat(priceMatches[0].replace(/[^0-9.]/g, ''));
                  if (!price || isNaN(price)) continue;

                  var img = el.querySelector('img');
                  var imgUrl = img ? (img.currentSrc || img.src || img.getAttribute('data-src') || '') : '';
                  var anchor = el.tagName === 'A' ? el : el.querySelector('a[href]');
                  var href = anchor ? anchor.getAttribute('href') : '';
                  var lines = txt.split('\n').map(function(s){return s.trim();}).filter(function(s){return s.length > 3 && !s.startsWith('₹') && !s.match(/^\d+%?\s*off/i);});
                  var title = lines.find(function(s){ return s.toLowerCase().indexOf('hot wheels') !== -1 || s.toLowerCase().indexOf('hotwheels') !== -1; }) || lines[0] || 'Hot Wheels';

                  // Inspect actual action buttons inside the card to avoid false Out-of-Stock misclassification
                  var btns = el.querySelectorAll('button, [role="button"]');
                  var hasAddBtn = false;
                  var hasNotifyBtn = false;
                  for (var b = 0; b < btns.length; b++) {
                    var bt = (btns[b].innerText || '').trim().toLowerCase();
                    var disabled = btns[b].disabled || btns[b].getAttribute('aria-disabled') === 'true';
                    if (!disabled && (bt === 'add' || bt === '+' || bt === 'add to cart' || bt === 'add to basket' || bt.indexOf('add ') === 0)) {
                      hasAddBtn = true;
                    }
                    if (bt.indexOf('notify') !== -1 || bt.indexOf('remind') !== -1 || bt.indexOf('out of stock') !== -1 || bt.indexOf('sold out') !== -1) {
                      hasNotifyBtn = true;
                    }
                  }

                  var isSoon = !hasAddBtn && (low.indexOf('coming soon') !== -1 || low.indexOf('arriving soon') !== -1);
                  var isOut = !hasAddBtn && (hasNotifyBtn || low.indexOf('out of stock') !== -1 || low.indexOf('sold out') !== -1 || low.indexOf('currently unavailable') !== -1);
                  var etaMatch = txt.match(/\b(\d+\s*(?:mins?|minutes?|hrs?|hours?))\b/i);
                  var eta = etaMatch ? etaMatch[1] : '';

                  var key = title + '|' + price;
                  if (seen[key]) continue;
                  seen[key] = true;
                  results.push({
                    title: title,
                    price: price,
                    img: imgUrl,
                    href: href || '',
                    eta: eta,
                    status: isSoon ? 'COMING_SOON' : (isOut ? 'OUT_OF_STOCK' : 'IN_STOCK')
                  });
                }
                return JSON.stringify(results.slice(0, 30));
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
                    val etaText = o.optString("eta", "").ifBlank { target.storeName }
                    list.add(
                        StoreProduct(
                            store = target.storeName,
                            id = "${target.storeName}_${title.hashCode()}",
                            name = title,
                            brand = "Hot Wheels",
                            price = price,
                            variant = target.storeName,
                            etaText = etaText,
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
