package xyz.draumaz.kuda.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Zero-extra-dependency HttpURLConnection client for the Kuda Docker server, matching
 * Sustenance's SyncApiClient pattern with gzip compression on uploads and downloads.
 */
class KudaApiClient(
    baseUrl: String,
    private val authToken: String,
) {
    private val base = normalizeUrl(baseUrl)

    suspend fun ping(): Result<PingResult> = request("GET", "/v1/ping", null).mapCatching { body ->
        val obj = JSONObject(body)
        PingResult(
            version = obj.optString("version", "1.0.0"),
            totalPoints = obj.optLong("total_points"),
            totalVisits = obj.optLong("total_visits"),
            totalPlaces = obj.optLong("total_places"),
        )
    }

    suspend fun pushPoints(
        deviceId: String,
        deviceName: String,
        batteryPct: Int?,
        points: List<RawPoint>,
    ): Result<Int> {
        val body = JSONObject().apply {
            put("device_id", deviceId)
            put("device_name", deviceName)
            batteryPct?.let { put("battery_pct", it) }
            put("points", LocalQueueDb.pointsToJsonArray(points))
        }
        return request("POST", "/v1/points/batch", body.toString()).mapCatching { text ->
            val obj = JSONObject(text)
            obj.optInt("accepted", 0) + obj.optInt("deduped", 0)
        }
    }

    suspend fun getDayRaw(date: String): Result<String> {
        val tzMin = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        return request(
            "GET",
            "/v1/timeline/day?date=${URLEncoder.encode(date, "UTF-8")}&tz_offset=$tzMin",
            null,
        )
    }

    suspend fun getCalendar(month: String): Result<Map<String, CalendarDayStat>> {
        val tzMin = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        return request(
            "GET",
            "/v1/timeline/calendar?month=${URLEncoder.encode(month, "UTF-8")}&tz_offset=$tzMin",
            null,
        ).mapCatching { text ->
            val days = JSONObject(text).optJSONObject("days") ?: return@mapCatching emptyMap()
            buildMap {
                days.keys().forEach { k ->
                    val st = days.getJSONObject(k)
                    put(
                        k,
                        CalendarDayStat(
                            pointCount = st.optInt("point_count"),
                            visitCount = st.optInt("visit_count"),
                            distanceM = st.optDouble("distance_m"),
                        ),
                    )
                }
            }
        }
    }

    suspend fun updateTimelineItem(id: Long, patch: JSONObject): Result<TimelineItem> =
        request("PATCH", "/v1/timeline/items/$id", patch.toString()).mapCatching { parseTimelineItem(JSONObject(it)) }

    suspend fun refreshVisitPlace(id: Long, query: String? = null): Result<TimelineItem> {
        val body = JSONObject().put("place_name", query)
        return request("POST", "/v1/timeline/items/$id/refresh-place", body.toString()).mapCatching {
            val item = parseTimelineItem(JSONObject(it))
            // Older servers ignore the name. Rank before the editor takes its first four results.
            if (query == null) item else item.copy(candidates = item.candidates.sortedBy { candidate ->
                when {
                    candidate.name.equals(query, ignoreCase = true) -> 0
                    candidate.name.contains(query, ignoreCase = true) -> 1
                    else -> 2
                }
            })
        }
    }

    suspend fun deleteTimelineItem(id: Long): Result<Unit> =
        request("DELETE", "/v1/timeline/items/$id", null).map { }

    suspend fun listPlaces(query: String = ""): Result<List<Place>> =
        request("GET", "/v1/places?q=${URLEncoder.encode(query, "UTF-8")}", null).mapCatching { text ->
            val arr = JSONObject(text).optJSONArray("places") ?: return@mapCatching emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        Place(
                            id = o.getLong("id"),
                            provider = o.optString("provider", "osm"),
                            name = o.optString("name"),
                            category = o.optString("category", "place"),
                            address = o.optString("address"),
                            lat = o.optDouble("lat"),
                            lon = o.optDouble("lon"),
                            radiusM = o.optDouble("radius_m", 60.0),
                            isCustom = o.optBoolean("is_custom", false),
                            customLabel = o.optString("custom_label"),
                            visitCount = o.optInt("visit_count", 0),
                            totalDwellMs = o.optLong("total_dwell_ms", 0L),
                        )
                    )
                }
            }
        }

    suspend fun getHeatmap(from: String? = null, zoom: Double = 11.0): Result<HeatmapData> {
        val fromPart = if (!from.isNullOrBlank()) "&from=${URLEncoder.encode(from, "UTF-8")}" else ""
        return request("GET", "/v1/heatmap?zoom=$zoom$fromPart", null).mapCatching { text ->
            val obj = JSONObject(text)
            val arr = obj.optJSONArray("cells")
            val cells = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val c = arr.getJSONObject(i)
                        add(HeatmapCell(c.getDouble("lat"), c.getDouble("lon"), c.optInt("weight", 1)))
                    }
                }
            }
            val rbObj = obj.optJSONObject("recent_bounds")
            val recentBounds = rbObj?.let { rb ->
                GeoBounds(
                    minLat = rb.optDouble("min_lat"),
                    minLon = rb.optDouble("min_lon"),
                    maxLat = rb.optDouble("max_lat"),
                    maxLon = rb.optDouble("max_lon"),
                    centerLat = rb.optDouble("center_lat"),
                    centerLon = rb.optDouble("center_lon"),
                )
            }
            HeatmapData(
                cells = cells,
                totalPoints = obj.optLong("total_points"),
                exploredCells = obj.optLong("explored_cells"),
                cellSizeM = obj.optDouble("cell_size_m", 100.0),
                recentBounds = recentBounds,
            )
        }
    }

    suspend fun importGoogleJson(
        inputStream: InputStream,
        totalBytes: Long = -1L,
        onUploading: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onIngesting: () -> Unit = {},
    ): Result<String> = withContext(Dispatchers.IO) {
        if (base.isBlank()) return@withContext Result.failure(Exception("Server URL is empty"))
        val conn = (URL("$base/v1/import/google").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 300_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $authToken")
            }
            if (totalBytes > 0L) {
                conn.setFixedLengthStreamingMode(totalBytes)
            } else {
                conn.setChunkedStreamingMode(64 * 1024)
            }
            onUploading(0L, totalBytes)
            conn.outputStream.use { out ->
                val buf = ByteArray(32 * 1024)
                var sent = 0L
                var lastReportMs = 0L
                while (true) {
                    val read = inputStream.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    sent += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 80L) {
                        lastReportMs = now
                        onUploading(sent, totalBytes)
                    }
                }
                out.flush()
                onUploading(sent, totalBytes)
            }
            onIngesting()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return@withContext Result.failure(Exception(parseErr(body, code)))
            }
            val o = JSONObject(body)
            Result.success(
                "Imported ${o.optInt("points_inserted")} pts, ${o.optInt("visits_seeded")} visits (${o.optString("format")})"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun request(method: String, path: String, jsonBody: String?): Result<String> =
        withContext(Dispatchers.IO) {
            if (base.isBlank()) return@withContext Result.failure(Exception("Server URL is empty"))
            val url = try {
                URL("$base$path")
            } catch (_: Exception) {
                return@withContext Result.failure(Exception("Invalid server URL"))
            }
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 12_000
                conn.readTimeout = 45_000
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Accept-Encoding", "gzip")
                if (authToken.isNotBlank()) {
                    conn.setRequestProperty("Authorization", "Bearer $authToken")
                }
                if (jsonBody != null) {
                    val compressed = gzip(jsonBody.toByteArray(Charsets.UTF_8))
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.setRequestProperty("Content-Encoding", "gzip")
                    conn.outputStream.use { it.write(compressed) }
                }
                val code = conn.responseCode
                val raw = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = raw?.let { s ->
                    val decoded = if (conn.contentEncoding.orEmpty().contains("gzip", ignoreCase = true)) {
                        GZIPInputStream(s)
                    } else s
                    decoded.bufferedReader(Charsets.UTF_8).use { it.readText() }
                }.orEmpty()
                if (code !in 200..299) {
                    return@withContext Result.failure(Exception(parseErr(text, code)))
                }
                Result.success(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                conn.disconnect()
            }
        }

    private fun parseErr(body: String, code: Int): String =
        runCatching { JSONObject(body).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "HTTP $code"

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isNotEmpty() && !s.startsWith("http://") && !s.startsWith("https://")) {
                s = "http://$s"
            }
            return s
        }

        fun parseDayTimeline(json: String): DayTimeline {
            val obj = JSONObject(json)
            val arr = obj.optJSONArray("items")
            val items = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        add(parseTimelineItem(arr.getJSONObject(i)))
                    }
                }
            }
            val sumObj = obj.optJSONObject("summary")
            val summary = DaySummary(
                totalDistanceM = sumObj?.optDouble("total_distance_m", 0.0) ?: 0.0,
                movingDurationMs = sumObj?.optLong("moving_duration_ms", 0L) ?: 0L,
                visitCount = sumObj?.optInt("visit_count", 0) ?: 0,
                pointCount = sumObj?.optInt("point_count", 0) ?: 0,
            )
            return DayTimeline(
                date = obj.optString("date"),
                items = items,
                summary = summary,
                rawPointCount = obj.optInt("raw_point_count", 0),
                startingPlace = obj.optJSONObject("starting_place")?.let {
                    StartingPlace(
                        name = it.optString("name"),
                        address = it.optString("address"),
                        category = it.optString("category"),
                        lat = it.getDouble("lat"),
                        lon = it.getDouble("lon"),
                        previousDay = it.optBoolean("previous_day"),
                    )
                },
            )
        }

        fun parseTimelineItem(o: JSONObject): TimelineItem {
            fun parseLine(key: String): List<Pair<Double, Double>> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return buildList(a.length()) {
                    for (i in 0 until a.length()) {
                        val pt = a.optJSONArray(i) ?: continue
                        if (pt.length() >= 2) add(pt.getDouble(0) to pt.getDouble(1))
                    }
                }
            }
            val candArr = o.optJSONArray("candidates")
            val cands = buildList {
                if (candArr != null) {
                    for (i in 0 until candArr.length()) {
                        val c = candArr.getJSONObject(i)
                        add(
                            PlaceCandidate(
                                placeId = if (c.isNull("place_id")) null else c.optLong("place_id"),
                                name = c.optString("name"),
                                category = c.optString("category", "place"),
                                address = c.optString("address"),
                                lat = c.optDouble("lat"),
                                lon = c.optDouble("lon"),
                                distanceM = c.optDouble("distance_m", 0.0),
                                score = c.optDouble("score", 0.0),
                                provider = c.optString("provider", "osm"),
                            )
                        )
                    }
                }
            }
            return TimelineItem(
                id = o.getLong("id"),
                kind = o.optString("kind", "visit"),
                startMs = o.optLong("start_ms"),
                endMs = o.optLong("end_ms"),
                lat = o.optDouble("lat"),
                lon = o.optDouble("lon"),
                placeId = if (o.isNull("place_id")) null else o.optLong("place_id"),
                placeName = o.optString("place_name"),
                placeCategory = o.optString("place_category"),
                placeAddress = o.optString("place_address"),
                placeConfidence = o.optDouble("place_confidence", 0.0),
                userConfirmed = o.optBoolean("user_confirmed", false),
                activityMode = o.optString("activity_mode"),
                distanceM = o.optDouble("distance_m", 0.0),
                polyline = parseLine("polyline"),
                snappedPolyline = parseLine("snapped_polyline"),
                pointCount = o.optInt("point_count", 0),
                candidates = cands,
                retroactiveUpdated = o.optInt("retroactive_updated", 0),
            )
        }
    }
}
