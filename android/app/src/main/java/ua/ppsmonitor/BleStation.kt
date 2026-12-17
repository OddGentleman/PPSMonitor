package ua.ppsmonitor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Reads a Bluetti station directly over Bluetooth LE, without an ESP32. Read only.
 * One worker thread connects, polls once per [periodMs] and reconnects after failures.
 */
@SuppressLint("MissingPermission") // Callers check BLUETOOTH_CONNECT before start().
class BleStation(
    private val context: Context,
    private val address: String,
    private val knownName: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onReading(model: Bluetti.Model, name: String, reading: Bluetti.Reading)
        fun onLink(connected: Boolean, model: Bluetti.Model?, name: String, encrypted: Boolean, rssi: Int?)
    }

    @Volatile var periodMs = 1000L
    private val wake = Semaphore(0)
    @Volatile private var running = false
    private var worker: Thread? = null
    private var gatt: BluetoothGatt? = null
    private val events = LinkedBlockingQueue<Any>()
    private val replies = LinkedBlockingQueue<ByteArray>()
    @Volatile private var rssi: Int? = null
    /** Set when the station opens a key exchange ("**"), which it may send before any request. */
    @Volatile private var keyExchange = false
    /** The encrypted session of newer firmware, null for plain Modbus. Worker thread only. */
    private var crypto: BluettiCrypto? = null

    private fun notified(value: ByteArray) {
        if (BluettiCrypto.isKeyExchange(value)) keyExchange = true
        replies.offer(value)
    }

    private object Connected
    private object Disconnected
    private object Discovered
    private object DescriptorWritten
    private object Written
    private class Value(val uuid: UUID, val data: ByteArray)

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            events.offer(if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) Connected else Disconnected)
            if (newState != BluetoothProfile.STATE_CONNECTED) replies.offer(ByteArray(0))
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.offer(Discovered) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { events.offer(Discovered) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events.offer(DescriptorWritten) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { events.offer(Written) }
        override fun onReadRemoteRssi(g: BluetoothGatt, value: Int, status: Int) { if (status == BluetoothGatt.GATT_SUCCESS) rssi = value }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            events.offer(Value(c.uuid, if (status == BluetoothGatt.GATT_SUCCESS) value else ByteArray(0)))
        }
        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) events.offer(Value(c.uuid, if (status == BluetoothGatt.GATT_SUCCESS) c.value ?: ByteArray(0) else ByteArray(0)))
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == Bluetti.NOTIFY_UUID) notified(value)
        }
        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && c.uuid == Bluetti.NOTIFY_UUID) notified(c.value ?: return)
        }
    }

    fun start() {
        if (running) return
        running = true
        worker = Thread({ loop() }, "bluetti").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    private inline fun <reified T> await(ms: Long): T? {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (running) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            val e = events.poll(left, TimeUnit.MILLISECONDS) ?: return null
            if (e is T) return e
            if (e === Disconnected) return null
        }
        return null
    }

    private fun loop() {
        while (running) {
            var model: Bluetti.Model? = null
            var name = knownName
            var encrypted = false
            try {
                val session = connect()
                if (session != null) run session@{
                    val (tx, gattName) = session
                    if (gattName.isNotEmpty()) name = gattName
                    val m = Bluetti.findModel(name)
                    model = m
                    if (m == null) {
                        Log.w(TAG, "Unsupported station $name")
                        return@session
                    }
                    if (!handshake(tx)) { encrypted = true; return@session }
                    listener.onLink(true, m, name, crypto != null, rssi)
                    var misses = 0
                    var lastGood = SystemClock.elapsedRealtime()
                    var nextRssi = 0L
                    while (running) {
                        val started = SystemClock.elapsedRealtime()
                        if (started >= nextRssi) { gatt?.readRemoteRssi(); nextRssi = started + 10000 }
                        val collector = Bluetti.Collector()
                        val reading = read(m, tx, collector)
                        // A key exchange on a plain session: reconnect and run the handshake.
                        if (crypto == null && (collector.encrypted || keyExchange)) break
                        if (reading != null) {
                            reading.ms = SystemClock.elapsedRealtime()
                            misses = 0
                            lastGood = reading.ms
                            listener.onReading(m, name, reading)
                        } else if (++misses >= 3 || SystemClock.elapsedRealtime() - lastGood > 20000) break
                        pause(periodMs - (SystemClock.elapsedRealtime() - started))
                    }
                }
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                Log.w(TAG, "BLE error", e)
            } finally {
                close()
            }
            if (!running) break
            listener.onLink(false, model, name, encrypted, null)
            // A failed key exchange or an unknown station will not change on its own. Retry slowly.
            pause(if (encrypted || (model == null && name.isNotEmpty() && Bluetti.findModel(name) == null)) 60000 else 2500)
        }
        close()
    }

    /** Ends the current wait so the next reading (or reconnect) happens now. */
    fun kick() = wake.release()

    private fun pause(ms: Long) {
        if (ms <= 0 || !running) return
        try { if (wake.tryAcquire(ms, TimeUnit.MILLISECONDS)) wake.drainPermits() } catch (_: InterruptedException) { running = false }
    }

    @Suppress("DEPRECATION")
    private fun connect(): Pair<BluetoothGattCharacteristic, String>? {
        events.clear(); replies.clear()
        keyExchange = false
        crypto = null
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) { pause(5000); return null }
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        gatt = g
        if (await<Connected>(12000) == null) { pause(2000); return null }
        g.requestMtu(247)
        await<Discovered>(3000)
        if (!g.discoverServices() || await<Discovered>(10000) == null) return null
        var tx: BluetoothGattCharacteristic? = null
        var rx: BluetoothGattCharacteristic? = null
        for (s in g.services) {
            if (tx == null) tx = s.getCharacteristic(Bluetti.WRITE_UUID)
            if (rx == null) rx = s.getCharacteristic(Bluetti.NOTIFY_UUID)
        }
        if (tx == null || rx == null) { Log.w(TAG, "No FF01/FF02 characteristics"); return null }
        // The GAP name carries the model, e.g. AC1802330001234567.
        var gapName = ""
        g.getService(Bluetti.GAP_SERVICE)
            ?.getCharacteristic(Bluetti.DEVICE_NAME)?.let { c ->
                if (g.readCharacteristic(c)) await<Value>(3000)?.let { gapName = String(it.data, Charsets.US_ASCII).trim('\u0000', ' ') }
            }
        g.setCharacteristicNotification(rx, true)
        val cccd = rx.getDescriptor(Bluetti.CCCD_UUID) ?: return null
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
        else { cccd.value = enable; g.writeDescriptor(cccd) }
        if (!ok || await<DescriptorWritten>(5000) == null) return null
        return tx to gapName
    }

    @Suppress("DEPRECATION")
    private fun send(tx: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val g = gatt ?: return false
        val type = if (tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(tx, data, type) == BluetoothStatusCodes.SUCCESS
        else { tx.writeType = type; tx.value = data; g.writeCharacteristic(tx) }
        if (ok && type == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) await<Written>(2000)
        return ok
    }

    /**
     * Encrypted firmware sends a challenge right after notifications are enabled.
     * Returns false only when a key exchange started and failed.
     */
    private fun handshake(tx: BluetoothGattCharacteristic): Boolean {
        val first = replies.poll(2500, TimeUnit.MILLISECONDS) ?: return true // plain firmware stays silent
        if (!BluettiCrypto.isKeyExchange(first)) return true
        val session = BluettiCrypto()
        val deadline = SystemClock.elapsedRealtime() + 15000
        var part: ByteArray? = first
        try {
            while (!session.ready) {
                if (part == null || part.isEmpty()) return false
                val out = session.feed(part)
                if (out is BluettiCrypto.Send && !send(tx, out.bytes)) return false
                if (session.ready) break
                val left = deadline - SystemClock.elapsedRealtime()
                part = if (left > 0) replies.poll(left, TimeUnit.MILLISECONDS) else null
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Key exchange refused", e)
            return false
        }
        Log.i(TAG, "Encrypted session ready")
        crypto = session
        return true
    }

    /** Reads every range of the model; null if the required first range fails. */
    private fun read(model: Bluetti.Model, tx: BluetoothGattCharacteristic, c: Bluetti.Collector): Bluetti.Reading? {
        val out = Bluetti.Reading()
        Bluetti.plan(model).forEachIndexed { i, range ->
            c.expect(range.count)
            replies.clear()
            val session = crypto
            val command = Bluetti.readCommand(range).let { session?.encrypt(it) ?: it }
            var result = if (send(tx, command)) Bluetti.Result.MORE else Bluetti.Result.BAD
            val deadline = SystemClock.elapsedRealtime() + 1800
            while (result == Bluetti.Result.MORE) {
                val left = deadline - SystemClock.elapsedRealtime()
                val part = if (left > 0) replies.poll(left, TimeUnit.MILLISECONDS) else null
                if (part == null || part.isEmpty()) { result = Bluetti.Result.BAD; break }
                if (session == null) { result = c.feed(part); continue }
                when (val out = session.feed(part)) {
                    is BluettiCrypto.Data -> result = c.feed(out.bytes)
                    is BluettiCrypto.Send -> send(tx, out.bytes)
                    else -> {}
                }
            }
            if (session == null && (c.encrypted || keyExchange)) return null
            if (result == Bluetti.Result.DONE) Bluetti.apply(model, range, c, out)
            else if (i == 0) return null
        }
        Bluetti.finish(model, out)
        return out
    }

    private fun close() {
        gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gatt = null
    }

    companion object { private const val TAG = "BleStation" }
}
