package xyz.draumaz.kuda.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class LocalQueueDb(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE queued_points (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                device_id TEXT NOT NULL,
                recorded_at_ms INTEGER NOT NULL,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                accuracy_m REAL,
                altitude_m REAL,
                speed_mps REAL,
                bearing_deg REAL,
                activity_type TEXT NOT NULL DEFAULT 'UNKNOWN',
                activity_conf INTEGER,
                battery_pct INTEGER,
                provider TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'android',
                UNIQUE(device_id, recorded_at_ms) ON CONFLICT IGNORE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_queued_time ON queued_points(recorded_at_ms)")
        db.execSQL(
            """
            CREATE TABLE day_cache (
                date_key TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                cached_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun enqueue(point: RawPoint): Long {
        val cv = ContentValues().apply {
            put("device_id", point.deviceId)
            put("recorded_at_ms", point.recordedAtMs)
            put("lat", point.lat)
            put("lon", point.lon)
            point.accuracyM?.let { put("accuracy_m", it.toDouble()) }
            point.altitudeM?.let { put("altitude_m", it) }
            point.speedMps?.let { put("speed_mps", it.toDouble()) }
            point.bearingDeg?.let { put("bearing_deg", it.toDouble()) }
            put("activity_type", point.activityType)
            point.activityConf?.let { put("activity_conf", it) }
            point.batteryPct?.let { put("battery_pct", it) }
            put("provider", point.provider)
            put("source", point.source)
        }
        return writableDatabase.insertWithOnConflict(
            "queued_points",
            null,
            cv,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    fun pendingCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM queued_points", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun readBatch(limit: Int = 500): List<RawPoint> {
        val out = ArrayList<RawPoint>(limit.coerceAtMost(64))
        readableDatabase.rawQuery(
            """
            SELECT id, device_id, recorded_at_ms, lat, lon, accuracy_m, altitude_m,
                   speed_mps, bearing_deg, activity_type, activity_conf, battery_pct, provider, source
            FROM queued_points
            ORDER BY recorded_at_ms ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RawPoint(
                        id = c.getLong(0),
                        deviceId = c.getString(1),
                        recordedAtMs = c.getLong(2),
                        lat = c.getDouble(3),
                        lon = c.getDouble(4),
                        accuracyM = if (c.isNull(5)) null else c.getFloat(5),
                        altitudeM = if (c.isNull(6)) null else c.getDouble(6),
                        speedMps = if (c.isNull(7)) null else c.getFloat(7),
                        bearingDeg = if (c.isNull(8)) null else c.getFloat(8),
                        activityType = c.getString(9),
                        activityConf = if (c.isNull(10)) null else c.getInt(10),
                        batteryPct = if (c.isNull(11)) null else c.getInt(11),
                        provider = c.getString(12),
                        source = c.getString(13),
                    )
                )
            }
        }
        return out
    }

    fun deleteByIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val placeholders = ids.joinToString(",") { "?" }
            db.execSQL(
                "DELETE FROM queued_points WHERE id IN ($placeholders)",
                ids.map { it.toString() }.toTypedArray(),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun cacheDayJson(dateKey: String, json: String) {
        val cv = ContentValues().apply {
            put("date_key", dateKey)
            put("payload_json", json)
            put("cached_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("day_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun readCachedDayJson(dateKey: String): String? {
        readableDatabase.rawQuery(
            "SELECT payload_json FROM day_cache WHERE date_key = ?",
            arrayOf(dateKey),
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun clearAllCaches() {
        writableDatabase.delete("day_cache", null, null)
    }

    companion object {
        private const val DB_NAME = "kuda_local.db"
        private const val DB_VERSION = 1

        fun pointsToJsonArray(points: List<RawPoint>): JSONArray {
            val arr = JSONArray()
            for (p in points) {
                val obj = JSONObject()
                obj.put("device_id", p.deviceId)
                obj.put("recorded_at_ms", p.recordedAtMs)
                obj.put("lat", p.lat)
                obj.put("lon", p.lon)
                p.accuracyM?.let { obj.put("accuracy_m", it.toDouble()) }
                p.altitudeM?.let { obj.put("altitude_m", it) }
                p.speedMps?.let { obj.put("speed_mps", it.toDouble()) }
                p.bearingDeg?.let { obj.put("bearing_deg", it.toDouble()) }
                obj.put("activity_type", p.activityType)
                p.activityConf?.let { obj.put("activity_conf", it) }
                p.batteryPct?.let { obj.put("battery_pct", it) }
                obj.put("provider", p.provider)
                obj.put("source", p.source)
                arr.put(obj)
            }
            return arr
        }
    }
}
