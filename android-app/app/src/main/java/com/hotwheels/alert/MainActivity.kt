package com.hotwheels.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private val workName = "hotwheels_periodic_check"
    private lateinit var store: ConfigStore
    private lateinit var adapter: ProductAdapter

    private var selectedStoreFilter: String = "ALL"
    private var inStockOnlyFilter: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ConfigStore(this)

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

        // RecyclerView setup
        val rvProducts = findViewById<RecyclerView>(R.id.rvProducts)
        rvProducts.layoutManager = LinearLayoutManager(this)
        adapter = ProductAdapter { product -> openExternalUrl(product.buyUrl) }
        rvProducts.adapter = adapter

        // Filter Chips
        val chipAll = findViewById<Button>(R.id.chipAll)
        val chipBlinkit = findViewById<Button>(R.id.chipBlinkit)
        val chipToycra = findViewById<Button>(R.id.chipToycra)
        val chipFuncorp = findViewById<Button>(R.id.chipFuncorp)
        val chipInStock = findViewById<Button>(R.id.chipInStockOnly)

        fun updateChipVisuals() {
            chipAll.setBackgroundResource(if (selectedStoreFilter == "ALL") R.drawable.btn_3d_primary else R.drawable.btn_3d_chip)
            chipBlinkit.setBackgroundResource(if (selectedStoreFilter == "Blinkit") R.drawable.btn_3d_primary else R.drawable.btn_3d_chip)
            chipToycra.setBackgroundResource(if (selectedStoreFilter == "Toycra") R.drawable.btn_3d_primary else R.drawable.btn_3d_chip)
            chipFuncorp.setBackgroundResource(if (selectedStoreFilter == "Funcorp") R.drawable.btn_3d_primary else R.drawable.btn_3d_chip)
            chipInStock.setBackgroundResource(if (inStockOnlyFilter) R.drawable.btn_3d_accent else R.drawable.btn_3d_chip)
        }

        chipAll.setOnClickListener { selectedStoreFilter = "ALL"; updateChipVisuals(); refreshDashboard() }
        chipBlinkit.setOnClickListener { selectedStoreFilter = "Blinkit"; updateChipVisuals(); refreshDashboard() }
        chipToycra.setOnClickListener { selectedStoreFilter = "Toycra"; updateChipVisuals(); refreshDashboard() }
        chipFuncorp.setOnClickListener { selectedStoreFilter = "Funcorp"; updateChipVisuals(); refreshDashboard() }
        chipInStock.setOnClickListener { inStockOnlyFilter = !inStockOnlyFilter; updateChipVisuals(); refreshDashboard() }

        // Radar Setup fields
        val cbBlinkit = findViewById<CheckBox>(R.id.cbStoreBlinkit)
        val cbToycra = findViewById<CheckBox>(R.id.cbStoreToycra)
        val cbFuncorp = findViewById<CheckBox>(R.id.cbStoreFuncorp)
        val etAddressName = findViewById<EditText>(R.id.etAddressName)
        val etLat = findViewById<EditText>(R.id.etLat)
        val etLon = findViewById<EditText>(R.id.etLon)
        val etInterval = findViewById<EditText>(R.id.etInterval)
        val cbActiveHours = findViewById<CheckBox>(R.id.cbActiveHours)
        val etStartHour = findViewById<EditText>(R.id.etStartHour)
        val etEndHour = findViewById<EditText>(R.id.etEndHour)
        val etMaxPrice = findViewById<EditText>(R.id.etMaxPrice)
        val etKeywords = findViewById<EditText>(R.id.etKeywords)
        val etBotToken = findViewById<EditText>(R.id.etBotToken)
        val etChatId = findViewById<EditText>(R.id.etChatId)

        val cfg = store.loadConfig()
        cbBlinkit.isChecked = cfg.enableBlinkit
        cbToycra.isChecked = cfg.enableToycra
        cbFuncorp.isChecked = cfg.enableFuncorp
        etAddressName.setText(cfg.addressName)
        etLat.setText(cfg.lat.toString())
        etLon.setText(cfg.lon.toString())
        etInterval.setText(cfg.intervalMinutes.toString())
        cbActiveHours.isChecked = cfg.activeHoursEnabled
        etStartHour.setText(cfg.startHour.toString())
        etEndHour.setText(cfg.endHour.toString())
        etMaxPrice.setText(cfg.maxPrice?.toInt()?.toString().orEmpty())
        etKeywords.setText(cfg.keywords.joinToString(", "))
        etBotToken.setText(cfg.telegramBotToken)
        etChatId.setText(cfg.telegramChatId)

        findViewById<Button>(R.id.btn15m).setOnClickListener { etInterval.setText("15") }
        findViewById<Button>(R.id.btn30m).setOnClickListener { etInterval.setText("30") }
        findViewById<Button>(R.id.btn60m).setOnClickListener { etInterval.setText("60") }

        findViewById<Button>(R.id.btnUseGps).setOnClickListener {
            requestCurrentLocation(etLat, etLon)
        }

        fun saveCurrentInputs(scheduleEnabled: Boolean): Long? {
            val latVal = etLat.text.toString().toDoubleOrNull()
            val lonVal = etLon.text.toString().toDoubleOrNull()
            if (latVal == null || lonVal == null) {
                Toast.makeText(this, "Enter valid Latitude and Longitude.", Toast.LENGTH_SHORT).show()
                return null
            }

            val rawInterval = etInterval.text.toString().toLongOrNull() ?: 30L
            val interval = rawInterval.coerceAtLeast(15L)
            if (rawInterval < 15L) {
                etInterval.setText("15")
                Toast.makeText(this, "Android minimum interval is 15 min.", Toast.LENGTH_SHORT).show()
            }

            val startHr = (etStartHour.text.toString().toIntOrNull() ?: 7).coerceIn(0, 23)
            val endHr = (etEndHour.text.toString().toIntOrNull() ?: 23).coerceIn(0, 23)

            store.saveConfig(
                addressName = etAddressName.text.toString(),
                lat = latVal.toString(),
                lon = lonVal.toString(),
                intervalMinutes = interval,
                activeHoursEnabled = cbActiveHours.isChecked,
                startHour = startHr,
                endHour = endHr,
                maxPrice = etMaxPrice.text.toString(),
                keywords = etKeywords.text.toString(),
                telegramBotToken = etBotToken.text.toString(),
                telegramChatId = etChatId.text.toString(),
                scheduleEnabled = scheduleEnabled,
                enableBlinkit = cbBlinkit.isChecked,
                enableToycra = cbToycra.isChecked,
                enableFuncorp = cbFuncorp.isChecked,
            )
            return interval
        }

        val swipeRefresh = findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)
        fun triggerScanNow() {
            saveCurrentInputs(scheduleEnabled = store.loadConfig().scheduleEnabled) ?: run {
                swipeRefresh.isRefreshing = false
                return
            }
            val request = OneTimeWorkRequestBuilder<StockCheckWorker>()
                .setInputData(Data.Builder().putBoolean("force", true).build())
                .build()
            val wm = WorkManager.getInstance(this)
            wm.enqueue(request)
            wm.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
                if (info != null && info.state.isFinished) {
                    swipeRefresh.isRefreshing = false
                    refreshDashboard()
                }
            }
            Toast.makeText(this, "Scanning Blinkit, Toycra & Funcorp...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnScanNow).setOnClickListener {
            swipeRefresh.isRefreshing = true
            triggerScanNow()
        }
        swipeRefresh.setOnRefreshListener { triggerScanNow() }

        findViewById<Button>(R.id.btnSaveStart).setOnClickListener {
            val interval = saveCurrentInputs(scheduleEnabled = true) ?: return@setOnClickListener
            schedulePeriodicCheck(interval)
            refreshDashboard()
            Toast.makeText(this, "Radar scheduled every $interval min.", Toast.LENGTH_SHORT).show()
            bottomNav.selectedItemId = R.id.nav_drops
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(workName)
            store.setScheduleEnabled(false)
            refreshDashboard()
            Toast.makeText(this, "Background radar stopped.", Toast.LENGTH_SHORT).show()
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

        // Quick Apps Hub buttons
        findViewById<Button>(R.id.btnOpenInstamart).setOnClickListener {
            openStoreBrowser("Swiggy Instamart", "https://www.swiggy.com/instamart/search?query=hot%20wheels")
        }
        findViewById<Button>(R.id.btnOpenZepto).setOnClickListener {
            openStoreBrowser("Zepto", "https://www.zeptonow.com/search?query=hot+wheels")
        }
        findViewById<Button>(R.id.btnOpenKnd).setOnClickListener {
            openStoreBrowser("Karz & Dolls", "https://www.karzanddolls.com/search?q=hot+wheels")
        }
        findViewById<Button>(R.id.btnOpenBigBasket).setOnClickListener {
            openStoreBrowser("BigBasket", "https://www.bigbasket.com/ps/?q=hot+wheels")
        }
        findViewById<Button>(R.id.btnOpenAmazon).setOnClickListener {
            openStoreBrowser("Amazon India", "https://www.amazon.in/s?k=hot+wheels+die+cast")
        }

        updateChipVisuals()
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        refreshDashboard()
    }

    private fun refreshDashboard() {
        val cfg = store.loadConfig()
        val allProducts = store.getLastProducts()

        val filtered = allProducts.filter { p ->
            val storeMatch = selectedStoreFilter == "ALL" || p.store.equals(selectedStoreFilter, ignoreCase = true)
            val stockMatch = !inStockOnlyFilter || p.inStock
            storeMatch && stockMatch
        }

        val inStockProducts = allProducts.filter { it.inStock }
        val lowestInStock = inStockProducts.minOfOrNull { it.price }
        val lowestStr = if (lowestInStock != null) MultiStoreChecker.formatPrice(lowestInStock) else "--"

        findViewById<TextView>(R.id.tvHeroStats).text =
            "In Stock: ${inStockProducts.size}/${allProducts.size}  •  Lowest: $lowestStr"
        findViewById<TextView>(R.id.tvSchedulePill).text =
            if (cfg.scheduleEnabled) "LIVE • ${cfg.intervalMinutes}m" else "IDLE"
        findViewById<TextView>(R.id.tvLastRun).text = store.getLastStatus()

        val tvEmpty = findViewById<TextView>(R.id.tvEmptyFeed)
        tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(filtered)
    }

    private fun schedulePeriodicCheck(intervalMinutes: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<StockCheckWorker>(
            intervalMinutes,
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            workName,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    private fun openStoreBrowser(title: String, url: String) {
        val intent = Intent(this, StoreBrowserActivity::class.java)
            .putExtra("title", title)
            .putExtra("url", url)
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
    }

    private fun openExternalUrl(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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

    private fun requestCurrentLocation(etLat: EditText, etLon: EditText) {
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
        fetchSingleLocation(etLat, etLon)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 102) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                fetchSingleLocation(findViewById(R.id.etLat), findViewById(R.id.etLon))
            } else {
                Toast.makeText(this, "Location permission denied.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchSingleLocation(etLat: EditText, etLon: EditText) {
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
            applyLocation(etLat, etLon, lastKnown)
            return
        }

        Toast.makeText(this, "Getting current GPS location...", Toast.LENGTH_SHORT).show()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lm.getCurrentLocation(provider, CancellationSignal(), mainExecutor) { loc ->
                if (loc != null) {
                    applyLocation(etLat, etLon, loc)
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
                        applyLocation(etLat, etLon, location)
                    }
                },
                Looper.getMainLooper(),
            )
        }
    }

    private fun applyLocation(etLat: EditText, etLon: EditText, loc: Location) {
        etLat.setText("%.6f".format(loc.latitude))
        etLon.setText("%.6f".format(loc.longitude))
        Toast.makeText(this, "Location updated! Tap 'Save & Start Radar' to save.", Toast.LENGTH_SHORT).show()
    }
}
