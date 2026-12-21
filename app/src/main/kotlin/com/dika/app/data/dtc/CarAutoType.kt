package com.dika.app.data.dtc

import android.util.Log
import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.FidRegistry.TX_GET_INT
import com.dika.app.data.autoservice.SentinelDecoder
import com.dika.app.data.vehicle.BatchReadItem
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.util.readSystemProperty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The model code the car reports, BYD "AutoType" (Leopard 3 = 260): fid BODYWORK_AUTO_TYPE (dev
 * 1001, getInt), else `persist.sys.AutoType`.
 *
 * This holds only the pure decoding rule. The value itself — and the "read once per process"
 * memo — now lives in [com.dika.car.CarProfile.identity], published by [CarAutoTypeReader].
 * There is deliberately no process-wide cache here any more: the old object was one, and a
 * global that answers a question about the car is exactly what the profile replaced.
 */
object CarAutoType {
    internal const val TAG = "CarAutoType"
    internal const val DEV = 1001
    internal const val FID = 1087373328
    internal const val PROP = "persist.sys.AutoType"

    /** BYD's own DiCarServer skips these as "no model". */
    private val UNKNOWN = setOf(0, 255, 65535)

    /** A model code, or null for a failed read, a sentinel, 0, 255, 65535 or a negative value. */
    fun parse(raw: Int?): Int? = raw?.let { SentinelDecoder.decodeInt(it) }?.takeIf { it > 0 && it !in UNKNOWN }
}

/**
 * Reads the AutoType from the car once per process and publishes it into the car profile.
 *
 * The "once" is the profile: [CarProfile.identity] carries the model code once it is known, so a
 * second call returns it without touching the bus. A failed read leaves it null and is retried on
 * the next call, exactly as the old process-wide `known` field did — except the memo is now an
 * injectable value a test can seed or observe instead of a global it has to reset by reflection.
 */
@Singleton
class CarAutoTypeReader @Inject constructor(
    private val helper: HelperClient,
    private val profileSource: AppCarProfileSource,
) {
    private val lock = Mutex()

    /** Where the known value came from, for the diagnostic dump line. */
    @Volatile private var source: String = "none"

    /** The cached code, else one read (fid, then the property), logged as `car_autotype=… source=…`. */
    suspend fun read(): Int? {
        profileSource.profile.identity.autoType?.let { return it }
        return lock.withLock {
            profileSource.profile.identity.autoType?.let { return@withLock it }
            val fidReply = readFid()
            val fid = fidReply?.takeIf { it.first == 0 }?.let { CarAutoType.parse(it.second) }
            val prop = if (fid == null) readSystemProperty(CarAutoType.PROP) else null
            val fromProp = CarAutoType.parse(prop?.trim()?.toIntOrNull())
            val value = fid ?: fromProp
            source = when {
                fid != null -> "fid"
                fromProp != null -> "prop"
                else -> "none"
            }
            Log.i(
                CarAutoType.TAG,
                "car_autotype=${value ?: "?"} source=$source fid_reply=${fidReply?.let { "${it.first}/${it.second}" } ?: "-"} " +
                    "prop=${prop ?: "-"}",
            )
            if (value != null) profileSource.publishAutoType(value)
            value
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failed read is an unknown model, never a crash
    private suspend fun readFid(): Pair<Int, Int>? = try {
        helper.readBatch(listOf(BatchReadItem(TX_GET_INT, CarAutoType.DEV, CarAutoType.FID)))?.firstOrNull()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(CarAutoType.TAG, "fid read failed ${e.javaClass.simpleName}")
        null
    }

    /** The dump line; reads once when nothing is cached yet. */
    suspend fun dumpLine(): String {
        val value = read()
        return "car_autotype=${value ?: "?"} source=$source"
    }
}
