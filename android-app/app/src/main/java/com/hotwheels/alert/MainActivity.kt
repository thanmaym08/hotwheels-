package com.hotwheels.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private val workName = "hotwheels_periodic_check"
    private lateinit var store: ConfigStore
    private lateinit var adapter: ProductAdapter
    private lateinit var comingSoonAdapter: ComingSoonAdapter
    private lateinit var webScanner: WebStoreScanner

    private var selectedStatusFilter: String = "ALL"
    private var selectedStoreFilter: String = "ALL"
    private var searchQueryText: String = ""
    private var selectedIntervalMinutes: Long = 5L
    private var pendingGpsTriggerScan: Boolean = false

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshDashboard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ConfigStore(this)
        webScanner = WebStoreScanner(findViewById<WebView>(R.id.wvScanner))

        requestNotificationPermissionIfNeeded()

        val viewDrops = findViewById<View>(R.id.viewDrops)
        val viewStores = findViewById<View>(R.id.viewStores)
        val viewRadar = findViewById<View>(R.id.viewRadar)
        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)

        bottomNav.setOnItemSelectedListener { item ->
            val target = when (item.itemId) {
                R.id.nav_drops -> viewDrops
                R.id.nav_stores -> viewStores
                R.id.nav_radar -> viewRadar
                else -> viewDrops
            }
            listOf(viewDrops, viewStores, viewRadar).forEach { v ->
                if (v == target) {
                    v.alpha = 0f
                    v.visibility = View.VISIBLE
                    v.animate().alpha(1f).setDuration(220).start()
                } else {
                    v.visibility = View.GONE
                }
            }
            true
        }

        // 2-Column Showroom Grid
        val rvProducts = findViewById<RecyclerView>(R.id.rvProducts)
        rvProducts.layoutManager = GridLayoutManager(this, 2)
        adapter = ProductAdapter { product ->
            MultiStoreChecker.launchStoreProduct(this, product)
        }
        rvProducts.adapter = adapter

        // Horizontal Coming Soon Spotlight Carousel
        val rvComingSoon = findViewById<RecyclerView>(R.id.rvComingSoon)
        rvComingSoon.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        comingSoonAdapter = ComingSoonAdapter { product ->
            MultiStoreChecker.launchStoreProduct(this, product)
        }
        rvComingSoon.adapter = comingSoonAdapter

        // Live Search Filter
        findViewById<EditText>(R.id.etLiveSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQueryText = s?.toString()?.trim()?.lowercase().orEmpty()
                refreshDashboard()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        // Status filter chips
        val chipStatusAll = findViewById<Button>(R.id.chipStatusAll)
        val chipStatusInStock = findViewById<Button>(R.id.chipStatusInStock)
        val chipStatusComingSoon = findViewById<Button>(R.id.chipStatusComingSoon)
        val chipStatusRare = findViewById<Button>(R.id.chipStatusRare)

        // Store filter chips (Blinkit, Zepto, Instamart, BigBasket, FirstCry)
        val chipAll = findViewById<Button>(R.id.chipAll)
        val chipBlinkit = findViewById<Button>(R.id.chipBlinkit)
        val chipZepto = findViewById<Button>(R.id.chipZepto)
        val chipInstamart = findViewById<Button>(R.id.chipInstamart)
        val chipBigBasket = findViewById<Button>(R.id.chipBigBasket)
        val chipFirstCry = findViewById<Button>(R.id.chipFirstCry)

        fun styleChip(btn: Button, selected: Boolean, activeBg: Int, defaultTextColor: Int) {
            if (selected) {
                btn.setBackgroundResource(activeBg)
                btn.setTextColor(Color.WHITE)
            } else {
                btn.setBackgroundResource(R.drawable.btn_3d_chip)
                btn.setTextColor(defaultTextColor)
            }
        }

        fun updateFilterChipVisuals() {
            styleChip(chipStatusAll, selectedStatusFilter == "ALL", R.drawable.btn_3d_primary, Color.parseColor("#0F172A"))
            styleChip(chipStatusInStock, selectedStatusFilter == "IN_STOCK", R.drawable.btn_blinkit_buy, Color.parseColor("#0F172A"))
            styleChip(chipStatusComingSoon, selectedStatusFilter == "COMING_SOON", R.drawable.btn_coming_soon, Color.parseColor("#B45309"))
            styleChip(chipStatusRare, selectedStatusFilter == "RARE", R.drawable.btn_3d_accent, Color.parseColor("#BE185D"))

            styleChip(chipAll, selectedStoreFilter == "ALL", R.drawable.btn_3d_primary, Color.parseColor("#0F172A"))
            styleChip(chipBlinkit, selectedStoreFilter == "Blinkit", R.drawable.btn_3d_primary, Color.parseColor("#9A6700"))
            styleChip(chipZepto, selectedStoreFilter == "Zepto", R.drawable.btn_3d_primary, Color.parseColor("#6D28D9"))
            styleChip(chipInstamart, selectedStoreFilter == "Instamart", R.drawable.btn_3d_primary, Color.parseColor("#EA580C"))
            styleChip(chipBigBasket, selectedStoreFilter == "BigBasket", R.drawable.btn_3d_primary, Color.parseColor("#4D7C0F"))
            styleChip(chipFirstCry, selectedStoreFilter == "FirstCry", R.drawable.btn_3d_primary, Color.parseColor("#7E22CE"))
        }

        chipStatusAll.setOnClickListener { selectedStatusFilter = "ALL"; updateFilterChipVisuals(); refreshDashboard() }
        chipStatusInStock.setOnClickListener { selectedStatusFilter = "IN_STOCK"; updateFilterChipVisuals(); refreshDashboard() }
        chipStatusComingSoon.setOnClickListener { selectedStatusFilter = "COMING_SOON"; updateFilterChipVisuals(); refreshDashboard() }
        chipStatusRare.setOnClickListener { selectedStatusFilter = "RARE"; updateFilterChipVisuals(); refreshDashboard() }

        chipAll.setOnClickListener { selectedStoreFilter = "ALL"; updateFilterChipVisuals(); refreshDashboard() }
        chipBlinkit.setOnClickListener { selectedStoreFilter = "Blinkit"; updateFilterChipVisuals(); refreshDashboard() }
        chipZepto.setOnClickListener { selectedStoreFilter = "Zepto"; updateFilterChipVisuals(); refreshDashboard() }
        chipInstamart.setOnClickListener { selectedStoreFilter = "Instamart"; updateFilterChipVisuals(); refreshDashboard() }
        chipBigBasket.setOnClickListener { selectedStoreFilter = "BigBasket"; updateFilterChipVisuals(); refreshDashboard() }
        chipFirstCry.setOnClickListener { selectedStoreFilter = "FirstCry"; updateFilterChipVisuals(); refreshDashboard() }

        // Radar Setup fields
        val etAddressSearch = findViewById<EditText>(R.id.etAddressSearch)
        val etAddressName = findViewById<EditText>(R.id.etAddressName)
        val etPincode = findViewById<EditText>(R.id.etPincode)
        val etLat = findViewById<EditText>(R.id.etLat)
        val etLon = findViewById<EditText>(R.id.etLon)
        val cbBlinkit = findViewById<CheckBox>(R.id.cbStoreBlinkit)
        val cbZepto = findViewById<CheckBox>(R.id.cbStoreZepto)
        val cbInstamart = findViewById<CheckBox>(R.id.cbStoreInstamart)
        val cbBigBasket = findViewById<CheckBox>(R.id.cbStoreBigBasket)
        val cbFirstCry = findViewById<CheckBox>(R.id.cbStoreFirstCry)
        val cbActiveHours = findViewById<CheckBox>(R.id.cbActiveHours)
        val etStartHour = findViewById<EditText>(R.id.etStartHour)
        val etEndHour = findViewById<EditText>(R.id.etEndHour)
        val etPriorityKeywords = findViewById<EditText>(R.id.etPriorityKeywords)
        val cbAutoRare = findViewById<CheckBox>(R.id.cbAutoRare)
        val cbAlertEveryScan = findViewById<CheckBox>(R.id.cbAlertEveryScan)
        val etMaxPrice = findViewById<EditText>(R.id.etMaxPrice)
        val etBotToken = findViewById<EditText>(R.id.etBotToken)
        val etChatId = findViewById<EditText>(R.id.etChatId)
        val tvTimerModeHint = findViewById<TextView>(R.id.tvTimerModeHint)

        val timerButtons = mapOf(
            1L to findViewById<Button>(R.id.btnTimer1m),
            2L to findViewById<Button>(R.id.btnTimer2m),
            5L to findViewById<Button>(R.id.btnTimer5m),
            10L to findViewById<Button>(R.id.btnTimer10m),
            15L to findViewById<Button>(R.id.btnTimer15m),
            30L to findViewById<Button>(R.id.btnTimer30m),
            60L to findViewById<Button>(R.id.btnTimer60m),
        )

        fun updateTimerChips() {
            for ((mins, btn) in timerButtons) {
                val active = mins == selectedIntervalMinutes
                if (active) {
                    btn.setBackgroundResource(R.drawable.btn_3d_accent)
                    btn.setTextColor(Color.WHITE)
                } else {
                    btn.setBackgroundResource(R.drawable.btn_3d_chip)
                    btn.setTextColor(Color.parseColor("#0F172A"))
                }
            }
            tvTimerModeHint.text = if (selectedIntervalMinutes < 15L) {
                "Selected ${selectedIntervalMinutes}m • Live Race Mode (Foreground Service)"
            } else {
                "Selected ${selectedIntervalMinutes}m • Eco Mode (WorkManager, 0 MB idle RAM)"
            }
        }

        for ((mins, btn) in timerButtons) {
            btn.setOnClickListener {
                selectedIntervalMinutes = mins
                updateTimerChips()
            }
        }

        fun syncFieldsFromStore() {
            val c = store.loadConfig()
            selectedIntervalMinutes = c.intervalMinutes
            etAddressName.setText(c.addressName)
            etPincode.setText(c.pincode)
            etLat.setText(c.lat.toString())
            etLon.setText(c.lon.toString())
            cbBlinkit.isChecked = c.enableBlinkit
            cbZepto.isChecked = c.enableZepto
            cbInstamart.isChecked = c.enableInstamart
            cbBigBasket.isChecked = c.enableBigBasket
            cbFirstCry.isChecked = c.enableFirstCry
            cbActiveHours.isChecked = c.activeHoursEnabled
            etStartHour.setText(c.startHour.toString())
            etEndHour.setText(c.endHour.toString())
            etPriorityKeywords.setText(c.priorityKeywords.joinToString(", "))
            cbAutoRare.isChecked = c.autoDetectRare
            cbAlertEveryScan.isChecked = c.alertEveryScanOnWatchlist
            etMaxPrice.setText(c.maxPrice?.toInt()?.toString().orEmpty())
            etBotToken.setText(c.telegramBotToken)
            etChatId.setText(c.telegramChatId)
            updateTimerChips()
        }
        syncFieldsFromStore()

        val swipeRefresh = findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)
        fun runFullForegroundScan() {
            val cfg = store.loadConfig()
            swipeRefresh.isRefreshing = true
            Toast.makeText(this, "Scanning Blinkit, Zepto, Instamart, BigBasket & FirstCry...", Toast.LENGTH_SHORT).show()

            val allCollected = mutableListOf<StoreProduct>()
            val scanErrors = mutableListOf<String>()

            // 1. Run Blinkit API + FirstCry in background thread
            Thread {
                if (cfg.enableBlinkit) {
                    try {
                        val blinkitItems = MultiStoreChecker.fetchBlinkit(cfg.lat, cfg.lon, cfg.priorityKeywords)
                        synchronized(allCollected) { allCollected.addAll(blinkitItems) }
                    } catch (e: Exception) {
                        synchronized(scanErrors) { scanErrors.add("Blinkit: ${e.message}") }
                    }
                }
                if (cfg.enableFirstCry) {
                    try {
                        val fcItems = MultiStoreChecker.fetchFirstCry(cfg.pincode)
                        synchronized(allCollected) { allCollected.addAll(fcItems) }
                    } catch (e: Exception) {
                        synchronized(scanErrors) { scanErrors.add("FirstCry: ${e.message}") }
                    }
                }

                // 2. Run Zepto, Instamart, BigBasket via WebStoreScanner on UI thread
                runOnUiThread {
                    val webTargets = mutableListOf<WebStoreScanner.ScanTarget>()
                    if (cfg.enableZepto) {
                        webTargets.add(
                            WebStoreScanner.ScanTarget(
                                storeName = "Zepto",
                                url = "https://www.zeptonow.com/search?query=hot+wheels",
                                packageName = "com.zeptonow.app",
                                deepLinkBase = "zepto://",
                            ),
                        )
                    }
                    if (cfg.enableInstamart) {
                        webTargets.add(
                            WebStoreScanner.ScanTarget(
                                storeName = "Instamart",
                                url = "https://www.swiggy.com/instamart/search?query=hot%20wheels",
                                packageName = "in.swiggy.android",
                                deepLinkBase = "swiggy://",
                            ),
                        )
                    }
                    if (cfg.enableBigBasket) {
                        webTargets.add(
                            WebStoreScanner.ScanTarget(
                                storeName = "BigBasket",
                                url = "https://www.bigbasket.com/ps/?q=hot+wheels",
                                packageName = "com.bigbasket.mobileapp",
                                deepLinkBase = "https://www.bigbasket.com",
                            ),
                        )
                    }

                    if (webTargets.isEmpty()) {
                        Thread {
                            val summary = MultiStoreChecker.processFetchedProducts(this, store, allCollected, scanErrors)
                            val ts = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                            store.saveLastStatus("[$ts] $summary")
                            runOnUiThread {
                                swipeRefresh.isRefreshing = false
                                refreshDashboard()
                            }
                        }.start()
                        return@runOnUiThread
                    }

                    webScanner.configure(cfg.lat, cfg.lon, cfg.pincode, cfg.addressName)
                    webScanner.scanStores(
                        targets = webTargets,
                        onStoreDone = { _, items ->
                            synchronized(allCollected) { allCollected.addAll(items) }
                        },
                        onAllFinished = {
                            Thread {
                                val summary = MultiStoreChecker.processFetchedProducts(this, store, allCollected, scanErrors)
                                val ts = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                                store.saveLastStatus("[$ts] $summary")
                                runOnUiThread {
                                    swipeRefresh.isRefreshing = false
                                    refreshDashboard()
                                }
                            }.start()
                        },
                    )
                }
            }.start()
        }

        // Top Location Selector BottomSheet
        findViewById<View>(R.id.llLocationSelector).setOnClickListener {
            val dialog = BottomSheetDialog(this)
            val sheetView = layoutInflater.inflate(R.layout.bottom_sheet_location, null)
            dialog.setContentView(sheetView)

            val bsEtSearch = sheetView.findViewById<EditText>(R.id.bsEtSearch)
            sheetView.findViewById<Button>(R.id.bsBtnUseGps).setOnClickListener {
                dialog.dismiss()
                pendingGpsTriggerScan = true
                requestCurrentLocation(etAddressName, etPincode, etLat, etLon)
            }
            sheetView.findViewById<Button>(R.id.bsBtnFind).setOnClickListener {
                val query = bsEtSearch.text.toString().trim()
                if (query.isEmpty()) {
                    Toast.makeText(this, "Enter an area name or PIN code.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Toast.makeText(this, "Resolving $query...", Toast.LENGTH_SHORT).show()
                Thread {
                    try {
                        val geo = MultiStoreChecker.geocodeIndiaAddress(query)
                        store.updateLocationQuick(geo.displayName, geo.pincode, geo.lat, geo.lon)
                        runOnUiThread {
                            syncFieldsFromStore()
                            refreshDashboard()
                            dialog.dismiss()
                            runFullForegroundScan()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, "Lookup failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            dialog.show()
        }

        findViewById<Button>(R.id.btnFindAddress).setOnClickListener {
            val query = etAddressSearch.text.toString().trim()
            if (query.isEmpty()) {
                Toast.makeText(this, "Enter an area name or PIN code.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "Finding coordinates...", Toast.LENGTH_SHORT).show()
            Thread {
                try {
                    val geo = MultiStoreChecker.geocodeIndiaAddress(query)
                    runOnUiThread {
                        etAddressName.setText(geo.displayName)
                        if (geo.pincode.isNotBlank()) etPincode.setText(geo.pincode)
                        etLat.setText("%.6f".format(geo.lat))
                        etLon.setText("%.6f".format(geo.lon))
                        Toast.makeText(this, "Found ${geo.displayName}! Tap 'Save & Start Radar'.", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "Lookup failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnUseGps).setOnClickListener {
            pendingGpsTriggerScan = false
            requestCurrentLocation(etAddressName, etPincode, etLat, etLon)
        }

        fun saveCurrentInputs(scheduleEnabled: Boolean): Long? {
            val latVal = etLat.text.toString().toDoubleOrNull()
            val lonVal = etLon.text.toString().toDoubleOrNull()
            if (latVal == null || lonVal == null) {
                Toast.makeText(this, "Enter or search a valid location first.", Toast.LENGTH_SHORT).show()
                return null
            }
            val startHr = (etStartHour.text.toString().toIntOrNull() ?: 7).coerceIn(0, 23)
            val endHr = (etEndHour.text.toString().toIntOrNull() ?: 23).coerceIn(0, 23)

            store.saveConfig(
                addressName = etAddressName.text.toString(),
                pincode = etPincode.text.toString(),
                lat = latVal.toString(),
                lon = lonVal.toString(),
                intervalMinutes = selectedIntervalMinutes,
                activeHoursEnabled = cbActiveHours.isChecked,
                startHour = startHr,
                endHour = endHr,
                maxPrice = etMaxPrice.text.toString(),
                priorityKeywords = etPriorityKeywords.text.toString(),
                autoDetectRare = cbAutoRare.isChecked,
                alertEveryScanOnWatchlist = cbAlertEveryScan.isChecked,
                telegramBotToken = etBotToken.text.toString(),
                telegramChatId = etChatId.text.toString(),
                scheduleEnabled = scheduleEnabled,
                enableBlinkit = cbBlinkit.isChecked,
                enableZepto = cbZepto.isChecked,
                enableInstamart = cbInstamart.isChecked,
                enableBigBasket = cbBigBasket.isChecked,
                enableFirstCry = cbFirstCry.isChecked,
            )
            return selectedIntervalMinutes
        }

        fun triggerScanNow() {
            saveCurrentInputs(scheduleEnabled = store.loadConfig().scheduleEnabled) ?: run {
                swipeRefresh.isRefreshing = false
                return
            }
            runFullForegroundScan()
        }

        findViewById<Button>(R.id.btnScanNow).setOnClickListener { triggerScanNow() }
        swipeRefresh.setOnRefreshListener { triggerScanNow() }

        findViewById<Button>(R.id.btnSaveStart).setOnClickListener {
            val interval = saveCurrentInputs(scheduleEnabled = true) ?: return@setOnClickListener
            applySchedule(interval)
            refreshDashboard()
            runFullForegroundScan()
            Toast.makeText(this, "Radar running every ${interval}m!", Toast.LENGTH_SHORT).show()
            bottomNav.selectedItemId = R.id.nav_drops
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(workName)
            RadarForegroundService.stop(this)
            store.setScheduleEnabled(false)
            refreshDashboard()
            Toast.makeText(this, "Radar stopped.", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTestTelegram).setOnClickListener {
            val token = etBotToken.text.toString().trim()
            val chatId = etChatId.text.toString().trim()
            Thread {
                try {
                    MultiStoreChecker.sendTestTelegram(token, chatId)
                    runOnUiThread { Toast.makeText(this, "Telegram test sent!", Toast.LENGTH_SHORT).show() }
                } catch (e: Exception) {
                    runOnUiThread { Toast.makeText(this, "Telegram failed: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        // Quick Apps Launchers (Blinkit, Zepto, Instamart, BigBasket, FirstCry)
        findViewById<Button>(R.id.btnOpenBlinkitApp).setOnClickListener {
            openNativeAppOrBrowser(
                title = "Blinkit",
                packageName = "com.grofers.customerapp",
                deepLink = "grofers://search?q=hot%20wheels",
                webUrl = "https://blinkit.com/s/?q=hot%20wheels",
            )
        }
        findViewById<Button>(R.id.btnOpenZepto).setOnClickListener {
            openNativeAppOrBrowser(
                title = "Zepto",
                packageName = "com.zeptonow.app",
                deepLink = "zepto://search?query=hot%20wheels",
                webUrl = "https://www.zeptonow.com/search?query=hot+wheels",
            )
        }
        findViewById<Button>(R.id.btnZeptoWebLoc).setOnClickListener {
            openStoreBrowser("Zepto", "https://www.zeptonow.com/search?query=hot+wheels")
        }
        findViewById<Button>(R.id.btnOpenInstamart).setOnClickListener {
            openNativeAppOrBrowser(
                title = "Swiggy Instamart",
                packageName = "in.swiggy.android",
                deepLink = "swiggy://instamart/search?query=hot%20wheels",
                webUrl = "https://www.swiggy.com/instamart/search?query=hot%20wheels",
            )
        }
        findViewById<Button>(R.id.btnInstamartWebLoc).setOnClickListener {
            openStoreBrowser("Swiggy Instamart", "https://www.swiggy.com/instamart/search?query=hot%20wheels")
        }
        findViewById<Button>(R.id.btnOpenBigBasket).setOnClickListener {
            openNativeAppOrBrowser(
                title = "BigBasket",
                packageName = "com.bigbasket.mobileapp",
                deepLink = "https://www.bigbasket.com/ps/?q=hot+wheels",
                webUrl = "https://www.bigbasket.com/ps/?q=hot+wheels",
            )
        }
        findViewById<Button>(R.id.btnBbWebLoc).setOnClickListener {
            openStoreBrowser("BigBasket", "https://www.bigbasket.com/ps/?q=hot+wheels")
        }
        findViewById<Button>(R.id.btnOpenFirstCryApp).setOnClickListener {
            openNativeAppOrBrowser(
                title = "FirstCry",
                packageName = "fc.admin.fcp",
                deepLink = "https://www.firstcry.com/search?q=hot%20wheels",
                webUrl = "https://www.firstcry.com/search?q=hot%20wheels",
            )
        }
        findViewById<Button>(R.id.btnFirstCryWebLoc).setOnClickListener {
            openStoreBrowser("FirstCry", "https://www.firstcry.com/search?q=hot%20wheels")
        }

        updateFilterChipVisuals()
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(RadarForegroundService.ACTION_SCAN_DONE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(scanReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(scanReceiver, filter)
        }
        refreshDashboard()
    }

    override fun onPause() {
        try {
            unregisterReceiver(scanReceiver)
        } catch (_: Exception) {
        }
        super.onPause()
    }

    private fun refreshDashboard() {
        val cfg = store.loadConfig()
        val allowedStores = setOf("Blinkit", "Zepto", "Instamart", "BigBasket", "FirstCry")
        val allProducts = store.getLastProducts().filter { it.store in allowedStores }

        val comingSoonList = allProducts.filter { p ->
            p.isComingSoon &&
                (selectedStoreFilter == "ALL" || p.store.equals(selectedStoreFilter, ignoreCase = true)) &&
                (searchQueryText.isEmpty() || p.name.lowercase().contains(searchQueryText))
        }

        val llComingSoon = findViewById<View>(R.id.llComingSoonSection)
        if (comingSoonList.isNotEmpty() && selectedStatusFilter == "ALL") {
            llComingSoon.visibility = View.VISIBLE
            comingSoonAdapter.submitList(comingSoonList)
        } else {
            llComingSoon.visibility = View.GONE
        }

        val filtered = allProducts.filter { p ->
            val storeMatch = selectedStoreFilter == "ALL" || p.store.equals(selectedStoreFilter, ignoreCase = true)
            val statusMatch = when (selectedStatusFilter) {
                "IN_STOCK" -> p.status == StockStatus.IN_STOCK
                "COMING_SOON" -> p.status == StockStatus.COMING_SOON
                "RARE" -> p.isRare || p.isPriorityMatch
                else -> true
            }
            val searchMatch = searchQueryText.isEmpty() ||
                p.name.lowercase().contains(searchQueryText) ||
                p.store.lowercase().contains(searchQueryText)
            storeMatch && statusMatch && searchMatch
        }

        val inStockProducts = allProducts.filter { it.inStock }
        val totalComingSoon = allProducts.count { it.isComingSoon }
        val lowestInStock = inStockProducts.minOfOrNull { it.price }
        val lowestStr = if (lowestInStock != null) MultiStoreChecker.formatPrice(lowestInStock) else "--"

        val pinLabel = if (cfg.pincode.isNotBlank()) " • ${cfg.pincode}" else ""
        findViewById<TextView>(R.id.tvLocationHeader).text = if (store.hasUserSetLocation()) {
            "${cfg.addressName}$pinLabel ▾"
        } else {
            "Tap to Set Your Location ▾"
        }
        findViewById<TextView>(R.id.tvHeroStats).text =
            "Live: ${inStockProducts.size}  •  Coming Soon: $totalComingSoon  •  Lowest: $lowestStr"
        findViewById<TextView>(R.id.tvSchedulePill).text = when {
            !cfg.scheduleEnabled -> "⚡ RADAR IDLE"
            cfg.intervalMinutes < 15L -> "⚡ LIVE EVERY ${cfg.intervalMinutes}M"
            else -> "⚡ ECO EVERY ${cfg.intervalMinutes}M"
        }
        findViewById<TextView>(R.id.tvLastRun).text = store.getLastStatus()

        val tvEmpty = findViewById<TextView>(R.id.tvEmptyFeed)
        tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(filtered)
    }

    private fun applySchedule(intervalMinutes: Long) {
        val wm = WorkManager.getInstance(this)
        if (intervalMinutes < 15L) {
            wm.cancelUniqueWork(workName)
            RadarForegroundService.start(this)
        } else {
            RadarForegroundService.stop(this)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<StockCheckWorker>(
                intervalMinutes,
                TimeUnit.MINUTES,
            ).setConstraints(constraints).build()
            wm.enqueueUniquePeriodicWork(
                workName,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }

    private fun openNativeAppOrBrowser(
        title: String,
        packageName: String,
        deepLink: String,
        webUrl: String,
    ) {
        val uriCandidates = listOf(deepLink, webUrl)
        for (uriStr in uriCandidates) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
                    setPackage(packageName)
                }
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            startActivity(launchIntent)
            return
        }
        openStoreBrowser(title, webUrl)
    }

    private fun openStoreBrowser(title: String, url: String) {
        val intent = Intent(this, StoreBrowserActivity::class.java)
            .putExtra("title", title)
            .putExtra("url", url)
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101,
                )
            }
        }
    }

    private fun requestCurrentLocation(
        etName: EditText,
        etPincode: EditText,
        etLat: EditText,
        etLon: EditText,
    ) {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        if (!fineGranted && !coarseGranted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
                102,
            )
            return
        }
        fetchSingleLocation(etName, etPincode, etLat, etLon)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 102) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                fetchSingleLocation(
                    findViewById(R.id.etAddressName),
                    findViewById(R.id.etPincode),
                    findViewById(R.id.etLat),
                    findViewById(R.id.etLon),
                )
            } else {
                Toast.makeText(this, "Location permission denied.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchSingleLocation(
        etName: EditText,
        etPincode: EditText,
        etLat: EditText,
        etLon: EditText,
    ) {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }

        if (provider == null) {
            Toast.makeText(this, "Turn on GPS/Location in phone settings.", Toast.LENGTH_SHORT).show()
            return
        }

        val lastKnown = lm.getLastKnownLocation(provider)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        if (lastKnown != null) {
            applyLocationAndReverseGeocode(etName, etPincode, etLat, etLon, lastKnown)
            return
        }

        Toast.makeText(this, "Getting live GPS location...", Toast.LENGTH_SHORT).show()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lm.getCurrentLocation(provider, CancellationSignal(), mainExecutor) { loc ->
                if (loc != null) {
                    applyLocationAndReverseGeocode(etName, etPincode, etLat, etLon, loc)
                } else {
                    Toast.makeText(this, "Could not get GPS fix. Try again outdoors.", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(
                provider,
                object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        applyLocationAndReverseGeocode(etName, etPincode, etLat, etLon, location)
                    }
                },
                Looper.getMainLooper(),
            )
        }
    }

    private fun applyLocationAndReverseGeocode(
        etName: EditText,
        etPincode: EditText,
        etLat: EditText,
        etLon: EditText,
        loc: Location,
    ) {
        etLat.setText("%.6f".format(loc.latitude))
        etLon.setText("%.6f".format(loc.longitude))
        Toast.makeText(this, "GPS locked! Resolving locality & PIN...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val geo = MultiStoreChecker.reverseGeocodeIndia(loc.latitude, loc.longitude)
                if (pendingGpsTriggerScan) {
                    store.updateLocationQuick(geo.displayName, geo.pincode, loc.latitude, loc.longitude)
                }
                runOnUiThread {
                    etName.setText(geo.displayName)
                    if (geo.pincode.isNotBlank()) etPincode.setText(geo.pincode)
                    refreshDashboard()
                    if (pendingGpsTriggerScan) {
                        pendingGpsTriggerScan = false
                        findViewById<Button>(R.id.btnScanNow).performClick()
                    } else {
                        Toast.makeText(this, "Saved ${geo.displayName}! Tap 'Save & Start Radar'.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                if (pendingGpsTriggerScan) {
                    store.updateLocationQuick("GPS Location", "", loc.latitude, loc.longitude)
                }
                runOnUiThread {
                    refreshDashboard()
                    if (pendingGpsTriggerScan) {
                        pendingGpsTriggerScan = false
                        findViewById<Button>(R.id.btnScanNow).performClick()
                    } else {
                        Toast.makeText(this, "Coords filled! Tap 'Save & Start Radar'.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }
}
