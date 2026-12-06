package com.example.voicebrainlive.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.voicebrainlive.location.LocationTriggerStorage
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Resolves the phone's real current location and human-readable district/city name
 * for accurate morning & on-demand weather forecasts.
 *
 * Resolution hierarchy:
 * 1. Fresh live GPS/Network fix via FusedLocationProviderClient.getCurrentLocation (bounded timeout)
 * 2. Freshest fix between FusedLocationProviderClient.lastLocation and Android LocationManager providers
 * 3. Cached real phone fix from recent session
 * 4. Saved Home / Office geofence coordinates (preferring Home during morning/night hours)
 * 5. Recent Weather App notification location name geocoded via Open-Meteo
 * 6. System timezone capital fallback (flagged with isFallback = true)
 */
object PhoneLocationResolver {

    private const val TAG = "PhoneLocationResolver"
    private const val PREFS_NAME = "phone_location_cache"
    private const val KEY_LAT = "cached_lat"
    private const val KEY_LON = "cached_lon"
    private const val KEY_NAME = "cached_place_name"
    private const val KEY_TIME = "cached_timestamp"
    private const val KEY_GEO_GRID = "geocode_grid_key"
    private const val KEY_GEO_NAME = "geocode_grid_name"

    private const val FRESH_FIX_TIMEOUT_MS = 3_500L
    private const val LAST_FIX_TIMEOUT_MS = 1_200L
    private const val RECENT_FIX_MAX_AGE_MS = 30 * 60 * 1000L

    data class ResolvedLocation(
        val lat: Double,
        val lon: Double,
        val locationName: String,
        val source: String,
        val permissionGranted: Boolean,
        val isFallback: Boolean = false
    )

    fun hasFineLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCoarseLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasAnyLocationPermission(context: Context): Boolean =
        hasFineLocationPermission(context) || hasCoarseLocationPermission(context)

    suspend fun resolveCurrentLocation(
        context: Context,
        httpClient: OkHttpClient = defaultHttpClient()
    ): ResolvedLocation = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val fine = hasFineLocationPermission(appCtx)
        val coarse = hasCoarseLocationPermission(appCtx)
        val anyPerm = fine || coarse

        if (anyPerm) {
            val fresh = fetchFreshFusedLocation(appCtx, fine)
            val lastFused = if (fresh == null) fetchLastFusedLocation(appCtx) else null
            val platformBest = fetchBestPlatformLocation(appCtx, fine, coarse)

            val best = selectBestLocation(listOfNotNull(fresh, lastFused, platformBest))
            if (best != null && isValidCoordinate(best.latitude, best.longitude)) {
                val placeName = reverseGeocodeName(appCtx, best.latitude, best.longitude, httpClient)
                saveCachedPhoneLocation(appCtx, best.latitude, best.longitude, placeName)
                return@withContext ResolvedLocation(
                    lat = best.latitude,
                    lon = best.longitude,
                    locationName = placeName,
                    source = "phone_gps",
                    permissionGranted = true,
                    isFallback = false
                )
            }
        }

        // Fallback 1: Recent real phone location cached earlier on this device
        getCachedPhoneLocation(appCtx)?.let { cached ->
            val resolvedName = cached.locationName.ifBlank {
                reverseGeocodeName(appCtx, cached.lat, cached.lon, httpClient)
            }
            return@withContext cached.copy(
                locationName = resolvedName,
                permissionGranted = anyPerm
            )
        }

        // Fallback 2: Saved Home / Office location (prefer Home in morning/evening)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val home = LocationTriggerStorage.getHomeLocation(appCtx)
        val office = LocationTriggerStorage.getOfficeLocation(appCtx)
        val preferredSaved = if (hour in 5..10 || hour >= 19 || hour < 5) {
            home ?: office
        } else {
            office ?: home
        }
        if (preferredSaved != null && isValidCoordinate(preferredSaved.lat, preferredSaved.lng)) {
            val placeName = reverseGeocodeName(appCtx, preferredSaved.lat, preferredSaved.lng, httpClient)
            return@withContext ResolvedLocation(
                lat = preferredSaved.lat,
                lon = preferredSaved.lng,
                locationName = placeName,
                source = "saved_place",
                permissionGranted = anyPerm,
                isFallback = false
            )
        }

        // Fallback 3: Recent Weather App notification location name
        val notifCity = WeatherAppReader(appCtx).getLastKnownLocationName()
        if (!notifCity.isNullOrBlank()) {
            val geocoded = resolveCityLocation(notifCity, httpClient)
            if (!geocoded.isFallback) {
                return@withContext geocoded.copy(source = "weather_notification", permissionGranted = anyPerm)
            }
        }

        // Fallback 4: System Timezone regional capital
        val tzFallback = timezoneFallbackLocation()
        val label = if (!anyPerm) "${tzFallback.third} (ဖုန်း Location ခွင့်ပြုချက် လိုအပ်သည်)" else tzFallback.third
        ResolvedLocation(
            lat = tzFallback.first,
            lon = tzFallback.second,
            locationName = label,
            source = "timezone_fallback",
            permissionGranted = anyPerm,
            isFallback = true
        )
    }

    suspend fun resolveCityLocation(
        cityOrLocation: String,
        httpClient: OkHttpClient = defaultHttpClient()
    ): ResolvedLocation = withContext(Dispatchers.IO) {
        val raw = cityOrLocation.trim()
        if (raw.isBlank()) {
            val tz = timezoneFallbackLocation()
            return@withContext ResolvedLocation(tz.first, tz.second, tz.third, "timezone_fallback", true, isFallback = true)
        }

        matchKnownCity(raw)?.let { (lat, lon, name) ->
            return@withContext ResolvedLocation(lat, lon, name, "known_city", true, isFallback = false)
        }

        // Query Open-Meteo free Geocoding API for any city/district worldwide
        geocodeCityOnline(raw, httpClient)?.let { (lat, lon, name) ->
            return@withContext ResolvedLocation(lat, lon, name, "open_meteo_geocoding", true, isFallback = false)
        }

        val tz = timezoneFallbackLocation()
        ResolvedLocation(tz.first, tz.second, raw, "unresolved_city_fallback", true, isFallback = true)
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchFreshFusedLocation(context: Context, fineGranted: Boolean): Location? {
        return try {
            val priority = if (fineGranted) {
                Priority.PRIORITY_HIGH_ACCURACY
            } else {
                Priority.PRIORITY_BALANCED_POWER_ACCURACY
            }
            val client = LocationServices.getFusedLocationProviderClient(context)
            val cts = CancellationTokenSource()
            withTimeoutOrNull(FRESH_FIX_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { cts.cancel() }
                    client.getCurrentLocation(priority, cts.token)
                        .addOnSuccessListener { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                        .addOnCanceledListener {
                            if (cont.isActive) cont.resume(null)
                        }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Fresh fused location unavailable: ${t.javaClass.simpleName}")
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchLastFusedLocation(context: Context): Location? {
        return try {
            val client = LocationServices.getFusedLocationProviderClient(context)
            withTimeoutOrNull(LAST_FIX_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    client.lastLocation
                        .addOnSuccessListener { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Last fused location unavailable: ${t.javaClass.simpleName}")
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchBestPlatformLocation(
        context: Context,
        fineGranted: Boolean,
        coarseGranted: Boolean
    ): Location? {
        if (!fineGranted && !coarseGranted) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (fineGranted) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        val candidates = mutableListOf<Location>()
        for (provider in providers) {
            try {
                val loc = lm.getLastKnownLocation(provider)
                if (loc != null && isValidCoordinate(loc.latitude, loc.longitude)) {
                    candidates += loc
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }
        return selectBestLocation(candidates)
    }

    internal fun selectBestLocation(candidates: List<Location>): Location? {
        if (candidates.isEmpty()) return null
        val now = System.currentTimeMillis()
        val recent = candidates.filter { it.time > 0L && (now - it.time) in 0..RECENT_FIX_MAX_AGE_MS }
        if (recent.isNotEmpty()) {
            return recent.minByOrNull { if (it.hasAccuracy()) it.accuracy else 500f }
        }
        return candidates.maxByOrNull { it.time }
    }

    private suspend fun reverseGeocodeName(
        context: Context,
        lat: Double,
        lon: Double,
        httpClient: OkHttpClient
    ): String {
        val gridKey = String.format(Locale.US, "%.2f,%.2f", lat, lon)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_GEO_GRID, null) == gridKey) {
            prefs.getString(KEY_GEO_NAME, null)?.takeIf { it.isNotBlank() }?.let { return it }
        }

        // 1. Try Android platform Geocoder
        reverseGeocodeWithAndroid(context, lat, lon)?.let { name ->
            prefs.edit().putString(KEY_GEO_GRID, gridKey).putString(KEY_GEO_NAME, name).apply()
            return name
        }

        // 2. Try lightweight client-side HTTP reverse geocoder (no API key required)
        reverseGeocodeOnline(lat, lon, httpClient)?.let { name ->
            prefs.edit().putString(KEY_GEO_GRID, gridKey).putString(KEY_GEO_NAME, name).apply()
            return name
        }

        return "လက်ရှိတည်နေရာ"
    }

    @Suppress("DEPRECATION")
    private suspend fun reverseGeocodeWithAndroid(context: Context, lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        return try {
            val geocoder = Geocoder(context, Locale.getDefault())
            val addresses: List<Address>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                withTimeoutOrNull(2_000L) {
                    suspendCancellableCoroutine { cont ->
                        geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(result: MutableList<Address>) {
                                if (cont.isActive) cont.resume(result)
                            }
                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }
                }
            } else {
                geocoder.getFromLocation(lat, lon, 1)
            }
            val addr = addresses?.firstOrNull() ?: return null
            formatAddressLabel(addr)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun formatAddressLabel(addr: Address): String? {
        val district = addr.subLocality?.takeIf { it.isNotBlank() }
            ?: addr.thoroughfare?.takeIf { it.isNotBlank() }
        val city = addr.locality?.takeIf { it.isNotBlank() }
            ?: addr.subAdminArea?.takeIf { it.isNotBlank() }
            ?: addr.adminArea?.takeIf { it.isNotBlank() }
        return when {
            district != null && city != null && !district.equals(city, ignoreCase = true) -> "$district, $city"
            city != null -> city
            district != null -> district
            !addr.countryName.isNullOrBlank() -> addr.countryName
            else -> null
        }
    }

    private fun reverseGeocodeOnline(lat: Double, lon: Double, httpClient: OkHttpClient): String? {
        return try {
            val url = String.format(
                Locale.US,
                "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=%.4f&longitude=%.4f&localityLanguage=en",
                lat,
                lon
            )
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val locality = json.optString("locality").trim()
                val city = json.optString("city").trim()
                val subdiv = json.optString("principalSubdivision").trim()
                when {
                    locality.isNotBlank() && city.isNotBlank() && !locality.equals(city, ignoreCase = true) ->
                        "$locality, $city"
                    city.isNotBlank() -> city
                    locality.isNotBlank() -> locality
                    subdiv.isNotBlank() -> subdiv
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun geocodeCityOnline(query: String, httpClient: OkHttpClient): Triple<Double, Double, String>? {
        return try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val results = JSONObject(body).optJSONArray("results") ?: return null
                if (results.length() == 0) return null
                val first = results.getJSONObject(0)
                val lat = first.optDouble("latitude", Double.NaN)
                val lon = first.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lon.isNaN() || !isValidCoordinate(lat, lon)) return null
                val name = first.optString("name", query).ifBlank { query }
                val admin1 = first.optString("admin1", "").trim()
                val label = if (admin1.isNotBlank() && !admin1.equals(name, ignoreCase = true)) {
                    "$name, $admin1"
                } else {
                    name
                }
                Triple(lat, lon, label)
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun saveCachedPhoneLocation(context: Context, lat: Double, lon: Double, name: String) {
        if (!isValidCoordinate(lat, lon)) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAT, lat.toString())
            .putString(KEY_LON, lon.toString())
            .putString(KEY_NAME, name)
            .putLong(KEY_TIME, System.currentTimeMillis())
            .apply()
    }

    internal fun getCachedPhoneLocation(context: Context): ResolvedLocation? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull() ?: return null
        if (!isValidCoordinate(lat, lon)) return null
        val name = prefs.getString(KEY_NAME, null).orEmpty()
        return ResolvedLocation(
            lat = lat,
            lon = lon,
            locationName = name,
            source = "cached_phone_gps",
            permissionGranted = hasAnyLocationPermission(context),
            isFallback = false
        )
    }

    internal fun matchKnownCity(cityOrLocation: String): Triple<Double, Double, String>? {
        val q = cityOrLocation.trim().lowercase(Locale.ROOT)
        return when {
            // Myanmar cities
            q.contains("yangon") || q.contains("ရန်ကုန်") -> Triple(16.8409, 96.1735, "ရန်ကုန် (Yangon)")
            q.contains("mandalay") || q.contains("မန္တလေး") -> Triple(21.9588, 96.0891, "မန္တလေး (Mandalay)")
            q.contains("naypyidaw") || q.contains("nay pyi taw") || q.contains("နေပြည်တော်") -> Triple(19.7633, 96.0785, "နေပြည်တော် (Naypyidaw)")
            q.contains("taunggyi") || q.contains("တောင်ကြီး") -> Triple(20.7892, 97.0378, "တောင်ကြီး (Taunggyi)")
            q.contains("bago") || q.contains("ပဲခူး") -> Triple(17.3352, 96.4814, "ပဲခူး (Bago)")
            q.contains("mawlamyine") || q.contains("မော်လမြိုင်") -> Triple(16.4905, 97.6282, "မော်လမြိုင် (Mawlamyine)")
            q.contains("pathein") || q.contains("ပုသိမ်") -> Triple(16.7792, 94.7321, "ပုသိမ် (Pathein)")
            q.contains("monywa") || q.contains("မုံရွာ") -> Triple(22.1086, 95.1358, "မုံရွာ (Monywa)")
            q.contains("pyin oo lwin") || q.contains("ပြင်ဦးလွင်") || q.contains("မေမြို့") -> Triple(22.0350, 96.4568, "ပြင်ဦးလွင် (Pyin Oo Lwin)")
            q.contains("myitkyina") || q.contains("မြစ်ကြီးနား") -> Triple(25.3833, 97.4000, "မြစ်ကြီးနား (Myitkyina)")
            q.contains("bagan") || q.contains("ပုဂံ") -> Triple(21.1717, 94.8585, "ပုဂံ (Bagan)")

            // South Korea cities
            q.contains("seoul") || q.contains("ဆိုးလ်") || q.contains("서울") -> Triple(37.5665, 126.9780, "Seoul")
            q.contains("incheon") || q.contains("အင်ချွန်း") || q.contains("인천") -> Triple(37.4563, 126.7052, "Incheon")
            q.contains("suwon") || q.contains("ဆူဝမ်") || q.contains("수원") -> Triple(37.2636, 127.0286, "Suwon")
            q.contains("ansan") || q.contains("အန်ဆန်း") || q.contains("안산") -> Triple(37.3219, 126.8309, "Ansan")
            q.contains("bucheon") || q.contains("ဘူချွန်း") || q.contains("부천") -> Triple(37.5034, 126.7660, "Bucheon")
            q.contains("hwaseong") || q.contains("ဟွာဆောင်း") || q.contains("화성") -> Triple(37.1995, 126.8313, "Hwaseong")
            q.contains("pyeongtaek") || q.contains("ဖြောင်းထက်") || q.contains("평택") -> Triple(36.9921, 127.1129, "Pyeongtaek")
            q.contains("gimpo") || q.contains("ဂင်ဖို") || q.contains("김포") -> Triple(37.6152, 126.7156, "Gimpo")
            q.contains("busan") || q.contains("ပူဆန်") || q.contains("부산") -> Triple(35.1796, 129.0756, "Busan")
            q.contains("daegu") || q.contains("ဒယ်ဂူ") || q.contains("대구") -> Triple(35.8714, 128.6014, "Daegu")
            q.contains("daejeon") || q.contains("ဒယ်ဂျွန်း") || q.contains("대전") -> Triple(36.3504, 127.3845, "Daejeon")
            q.contains("gwangju") || q.contains("ဂွမ်ဂျူး") || q.contains("광주") -> Triple(35.1595, 126.8526, "Gwangju")
            q.contains("ulsan") || q.contains("အူလ်ဆန်") || q.contains("울산") -> Triple(35.5384, 129.3114, "Ulsan")
            q.contains("gimhae") || q.contains("ဂင်ဟဲ") || q.contains("김해") -> Triple(35.2285, 128.8894, "Gimhae")
            q.contains("changwon") || q.contains("ချန်းဝမ်") || q.contains("창원") -> Triple(35.2280, 128.6811, "Changwon")
            q.contains("cheonan") || q.contains("ချွန်းအန်") || q.contains("천안") -> Triple(36.8151, 127.1139, "Cheonan")
            q.contains("cheongju") || q.contains("ချောင်းဂျူး") || q.contains("청주") -> Triple(36.6424, 127.4890, "Cheongju")
            q.contains("jeju") || q.contains("ဂျယ်ဂျူး") || q.contains("제주") -> Triple(33.4996, 126.5312, "Jeju")

            // Regional international cities
            q.contains("tokyo") || q.contains("တိုကျို") -> Triple(35.6762, 139.6503, "Tokyo")
            q.contains("osaka") || q.contains("အိုဆာကာ") -> Triple(34.6937, 135.5023, "Osaka")
            q.contains("bangkok") || q.contains("ဘန်ကောက်") -> Triple(13.7563, 100.5018, "Bangkok")
            q.contains("chiang mai") || q.contains("ချင်းမိုင်") -> Triple(18.7883, 98.9853, "Chiang Mai")
            q.contains("singapore") || q.contains("စင်ကာပူ") -> Triple(1.3521, 103.8198, "Singapore")
            q.contains("kuala lumpur") || q.contains("ကွာလာလမ်ပူ") -> Triple(3.1390, 101.6869, "Kuala Lumpur")
            else -> null
        }
    }

    private fun timezoneFallbackLocation(): Triple<Double, Double, String> {
        val tzId = try { ZoneId.systemDefault().id } catch (_: Exception) { "Asia/Seoul" }
        return when {
            tzId.contains("Yangon", true) || tzId.contains("Rangoon", true) ->
                Triple(16.8409, 96.1735, "ရန်ကုန်")
            tzId.contains("Tokyo", true) ->
                Triple(35.6762, 139.6503, "Tokyo")
            tzId.contains("Bangkok", true) ->
                Triple(13.7563, 100.5018, "Bangkok")
            tzId.contains("Singapore", true) ->
                Triple(1.3521, 103.8198, "Singapore")
            tzId.contains("Kuala_Lumpur", true) ->
                Triple(3.1390, 101.6869, "Kuala Lumpur")
            else ->
                Triple(37.5665, 126.9780, "Seoul")
        }
    }

    private fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
            !(lat == 0.0 && lon == 0.0)

    private fun defaultHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
}
