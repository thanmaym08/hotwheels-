package com.hotwheels.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private val workName = "hotwheels_periodic_check"
    private lateinit var store: ConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ConfigStore(this)

        requestNotificationPermissionIfNeeded()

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
        val tvStatus = findViewById<TextView>(R.id.tvStatus)

        val cfg = store.loadConfig()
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
        refreshStatusText(tvStatus)

        findViewById<Button>(R.id.btn15m).setOnClickListener { etInterval.setText("15") }
        findViewById<Button>(R.id.btn30m).setOnClickListener { etInterval.setText("30") }
        findViewById<Button>(R.id.btn60m).setOnClickListener { etInterval.setText("60") }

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
            )
            return interval
        }

        findViewById<Button>(R.id.btnSaveStart).setOnClickListener {
            val interval = saveCurrentInputs(scheduleEnabled = true) ?: return@setOnClickListener
            schedulePeriodicCheck(interval)
            refreshStatusText(tvStatus)
            Toast.makeText(this, "Scheduled every $interval min.", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCheckNow).setOnClickListener {
            saveCurrentInputs(scheduleEnabled = store.loadConfig().scheduleEnabled) ?: return@setOnClickListener
            val request = OneTimeWorkRequestBuilder<StockCheckWorker>()
                .setInputData(Data.Builder().putBoolean("force", true).build())
                .build()
            val wm = WorkManager.getInstance(this)
            wm.enqueue(request)
            wm.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
                if (info != null && info.state.isFinished) {
                    refreshStatusText(tvStatus)
                }
            }
            Toast.makeText(this, "Checking Blinkit now...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(workName)
            store.setScheduleEnabled(false)
            refreshStatusText(tvStatus)
            Toast.makeText(this, "Background schedule stopped.", Toast.LENGTH_SHORT).show()
        }

        findViewById<TextView>(R.id.tvOpenBlinkitSearch).setOnClickListener {
            openUrl("https://blinkit.com/s/?q=hot%20wheels")
        }

        findViewById<Button>(R.id.btnUseGps).setOnClickListener {
            requestCurrentLocation(etLat, etLon)
        }

        findViewById<Button>(R.id.btnTestTelegram).setOnClickListener {
            val token = etBotToken.text.toString().trim()
            val chatId = etChatId.text.toString().trim()
            Thread {
                try {
                    BlinkitChecker.sendTestTelegram(token, chatId)
                    runOnUiThread {
                        Toast.makeText(this, "Telegram test sent!", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "Telegram failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    override fun onResume() {
        super.onResume()
        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        refreshStatusText(tvStatus)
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

    private fun refreshStatusText(tvStatus: TextView) {
        val cfg = store.loadConfig()
        val stateLabel = if (cfg.scheduleEnabled) "ACTIVE (every ${cfg.intervalMinutes}m)" else "STOPPED"
        tvStatus.text = "Schedule: $stateLabel\nLast run: ${store.getLastStatus()}"
        renderProductsList()
    }

    private fun renderProductsList() {
        val container = findViewById<LinearLayout>(R.id.llProductsContainer)
        val emptyView = findViewById<TextView>(R.id.tvEmptyCars)
        val products = store.getLastProducts()

        container.removeAllViews()
        if (products.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            return
        }
        emptyView.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        for (p in products) {
            val card = inflater.inflate(R.layout.item_product_card, container, false)
            card.findViewById<TextView>(R.id.tvCarName).text = p.name

            val priceText = if (p.price % 1.0 == 0.0) "₹${p.price.toInt()}" else "₹${"%.2f".format(p.price)}"
            card.findViewById<TextView>(R.id.tvCarPrice).text = priceText

            val badge = card.findViewById<TextView>(R.id.tvStockBadge)
            if (p.inStock) {
                badge.text = "IN STOCK"
                badge.setTextColor(Color.parseColor("#4ADE80"))
                badge.setBackgroundResource(R.drawable.badge_in_stock)
            } else {
                badge.text = "OUT OF STOCK"
                badge.setTextColor(Color.parseColor("#94A3B8"))
                badge.setBackgroundResource(R.drawable.badge_out_stock)
            }

            card.findViewById<Button>(R.id.btnBuyBlinkit).setOnClickListener {
                openUrl(BlinkitChecker.productUrl(p.id))
            }
            container.addView(card)
        }
    }

    private fun openUrl(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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
            val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
            if (granted) {
                val etLat = findViewById<EditText>(R.id.etLat)
                val etLon = findViewById<EditText>(R.id.etLon)
                fetchSingleLocation(etLat, etLon)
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
        Toast.makeText(this, "Location updated! Tap 'Save & Start' to save.", Toast.LENGTH_SHORT).show()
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
}
