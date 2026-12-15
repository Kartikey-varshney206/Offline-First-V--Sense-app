package com.vsense.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** Explicit peer group sockets and bonded RFCOMM. No router address is accepted here. */
@SuppressLint("MissingPermission")
object RadioLinks {
    private const val TYPE = "_vsense-radio._tcp"
    private const val INSTANCE = "V-Sense Relay"
    private const val PORT = 48767
    private val advertisement = Regex("vsense-([rs])-([0-9a-f]{16})(?:-([0-9a-f]{16}))?", RegexOption.IGNORE_CASE)
    private val rfcomm = UUID.fromString("1d7b9848-c391-4db1-9f33-c2bcec771676")
    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    data class Peer(val address: String, val label: String, val id: String? = null, val relay: Boolean = false,
                    val target: String? = null, val carriesGuardians: Boolean = false)
    var wifiPeers by mutableStateOf<List<Peer>>(emptyList()); private set
    var bluetoothPeers by mutableStateOf<List<Peer>>(emptyList()); private set
    var status by mutableStateOf("Radio exchange paused."); private set
    var active by mutableStateOf(false); private set
    var carrying by mutableStateOf(false); private set
    var connectedRelay by mutableStateOf(false); private set
    private var profile = ""
    private var wifi: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private var service: WifiP2pDnsSdServiceInfo? = null
    private var discovery: WifiP2pDnsSdServiceRequest? = null
    private var currentGroup: String? = null
    private var mayOwnGroup = false
    private var wifiTask: Job? = null
    private var btTask: Job? = null
    private var btClient: Job? = null
    private var automation: Job? = null
    private var nextWifi = 0L
    private var nextScan = 0L
    private var nextBluetooth = 0L
    private var advertiseGuardianCarry = false
    private val guardianWifiAttempts = mutableMapOf<String, Long>()
    @Volatile private var groupSocket: Closeable? = null
    @Volatile private var groupPeer: Socket? = null
    @Volatile private var bluetoothServer: BluetoothServerSocket? = null
    @Volatile private var bluetoothIn: BluetoothSocket? = null
    @Volatile private var bluetoothOut: BluetoothSocket? = null

    fun permissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        else add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    }.toTypedArray()

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun missingPermissions(context: Context) = permissions().filterNot { granted(context, it) }.toTypedArray()

    fun canUseRadio(context: Context) = permissions().any { granted(context, it) } || Build.VERSION.SDK_INT < 31

    fun start(context: Context, user: String, relay: Boolean) {
        val guardianCarry = RadioPackets.carryGuardians(user)
        if (active && profile == user && carrying == relay && advertiseGuardianCarry == guardianCarry) return
        stop(context)
        val app = context.applicationContext
        profile = user
        carrying = relay
        advertiseGuardianCarry = guardianCarry
        active = true
        val wifiPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (granted(app, wifiPermission)) startWifi(app)
        else status = "Grant Wi-Fi Direct permission in Radio files."
        if (Build.VERSION.SDK_INT < 31 || granted(app, Manifest.permission.BLUETOOTH_CONNECT)) startBluetooth(app)
        automation = jobScope.launch {
            var replenish = 0L
            nextBluetooth = SystemClock.elapsedRealtime() + 12_000
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                if (!relay && now >= replenish) {
                    replenish = now + 15_000
                    withContext(Dispatchers.IO) { runCatching { Mailbox.prepareRadio(app, user) } }
                }
                val guardianPending = withContext(Dispatchers.IO) { RadioPackets.hasGuardianTraffic(user) }
                val canDiscover = currentGroup == null && wifiTask?.isActive != true && now >= nextWifi
                if (canDiscover) {
                    guardianWifiAttempts.entries.removeAll { it.value <= now }
                    val carrier = if (guardianPending) wifiPeers.firstOrNull { it.carriesGuardians && it.address !in guardianWifiAttempts } else null
                    val sceneSender = if (relay) wifiPeers.firstOrNull { !it.relay && it.target == RadioPackets.discoveryId() } else null
                    if (carrier != null) {
                        guardianWifiAttempts[carrier.address] = now + 45_000
                        connectWifi(carrier)
                    } else if (sceneSender != null) connectWifi(sceneSender)
                    else if (now >= nextScan) scan(app)
                }
                if (now >= nextBluetooth && btClient?.isActive != true) {
                    nextBluetooth = now + 15_000
                    if (btTask?.isActive != true && (Build.VERSION.SDK_INT < 31 || granted(app, Manifest.permission.BLUETOOTH_CONNECT))) {
                        startBluetooth(app)
                    }
                    val carrier = RadioPackets.guardianBluetooth(user).takeIf { guardianPending }
                    val sceneHub = if (relay && carrier == null && withContext(Dispatchers.IO) { RadioPackets.hasRelayRequest() })
                        RadioPackets.bluetoothHub(user) else null
                    val destination = carrier ?: sceneHub
                    if (destination != null) {
                        refreshBluetooth(app)
                        bluetoothPeers.firstOrNull { it.address == destination }?.let { connectBluetooth(app, it) }
                    }
                }
                delay(2000)
            }
        }
    }

    fun chooseRelay(context: Context, user: String, peer: Peer) {
        val id = peer.id?.takeIf { peer.relay } ?: return
        val previous = RadioPackets.preferredRelay(user)
        RadioPackets.saveRelay(user, id, peer.label)
        start(context, user, false)
        if (previous != id) {
            wifiTask?.cancel()
            groupPeer?.closeSafely()
            groupSocket?.closeSafely()
            connectedRelay = false
            closeWifi(context)
            startWifi(context.applicationContext)
        }
    }

    fun restart(context: Context, user: String, relay: Boolean) {
        stop(context)
        start(context, user, relay)
    }

    private fun listener(message: String, success: () -> Unit = {}) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = success()
        override fun onFailure(reason: Int) { status = "$message (Wi-Fi Direct status $reason)." }
    }

    private fun startWifi(app: Context) {
        val manager = app.getSystemService(WifiP2pManager::class.java) ?: return
        val direct = manager.initialize(app, app.mainLooper) {
            status = "Wi-Fi Direct channel closed. Start radio exchange again."
        } ?: return
        wifi = manager
        channel = direct
        val role = if (carrying) "r" else "s"
        val target = if (carrying) "" else RadioPackets.preferredRelay(profile)?.let { "-$it" }.orEmpty()
        val local = WifiP2pDnsSdServiceInfo.newInstance("VSense-$role-${RadioPackets.discoveryId()}$target", TYPE,
            mapOf("v" to "1", "name" to Build.MODEL.take(24), "carry" to if (advertiseGuardianCarry) "1" else "0"))
        service = local
        fun addPeer(instance: String, address: String, label: String, advertisedName: String? = null, guardianCarry: Boolean? = null) {
            if (!active || channel !== direct || address.isBlank()) return
            val match = advertisement.matchEntire(instance)
            if (match == null && !instance.equals(INSTANCE, ignoreCase = true)) return
            val id = match?.groupValues?.get(2)?.lowercase()
            val existing = wifiPeers.firstOrNull { it.address == address || (id != null && it.id == id) }
            val name = advertisedName?.trim()?.take(32)?.takeIf { it.isNotBlank() }
                ?: existing?.label ?: label.ifBlank { "Nearby V-Sense phone" }
            val selected = match?.groups?.get(3)?.value?.lowercase()
            val peer = Peer(address, name, id, match?.groupValues?.get(1)?.equals("r", true) == true, selected,
                guardianCarry ?: existing?.carriesGuardians ?: false)
            wifiPeers = (wifiPeers.filterNot { it.address == peer.address || (peer.id != null && it.id == peer.id) } + peer).takeLast(20)
        }
        manager.setDnsSdResponseListeners(direct, { instance, type, device ->
            val serviceType = type.trimEnd('.')
            if (serviceType.equals(TYPE, true) || serviceType.equals("$TYPE.local", true)) {
                addPeer(instance, device.deviceAddress, device.deviceName.orEmpty())
            }
        }, { domain, record, device ->
            if (domain.trimEnd('.').endsWith(".$TYPE.local", ignoreCase = true) && record["v"] == "1") {
                addPeer(domain.substringBefore('.'), device.deviceAddress, device.deviceName.orEmpty(), record["name"], record["carry"] == "1")
            }
        })
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!active || channel !== direct) return
                if (intent.action == WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION) {
                    if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        if (mayOwnGroup) manager.addLocalService(direct, local, listener("Could not advertise Wi-Fi Direct") { scan(app) })
                    } else wifiPeers = emptyList()
                    return
                }
                manager.requestConnectionInfo(direct) { info ->
                    if (!active || channel !== direct) return@requestConnectionInfo
                    if (!info.groupFormed) {
                        groupSocket?.closeSafely()
                        groupPeer?.closeSafely()
                        currentGroup = null
                        return@requestConnectionInfo
                    }
                    manager.requestGroupInfo(direct) { group ->
                        if (active && channel === direct && group != null) exchangeGroup(info, group.`interface`)
                    }
                }
            }
        }.also {
            ContextCompat.registerReceiver(app, it, IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            }, ContextCompat.RECEIVER_EXPORTED)
        }
        // Never attach to a group's interface solely from an IP address or hijack a pre-existing group.
        manager.requestGroupInfo(direct) { group ->
            if (!active || channel !== direct) return@requestGroupInfo
            if (group != null) {
                status = "A Wi-Fi Direct group is already active. Disconnect it in system settings before starting this exchange."
                return@requestGroupInfo
            }
            mayOwnGroup = true
            manager.addLocalService(direct, local, listener("Could not advertise this Wi-Fi Direct service") { scan(app) })
        }
    }

    fun scan(context: Context) {
        nextScan = SystemClock.elapsedRealtime() + 12_000
        val manager = wifi ?: return
        val direct = channel ?: return
        if (!mayOwnGroup || currentGroup != null) return
        val request = discovery ?: WifiP2pDnsSdServiceRequest.newInstance().also { discovery = it }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (!granted(context, permission)) return
        fun scanFailed() {
            if (!active || channel !== direct || currentGroup != null) return
            status = "Waiting for Wi-Fi Direct to become available."
            jobScope.launch {
                delay(3500)
                if (active && channel === direct && currentGroup == null && wifiTask?.isActive != true) {
                    closeWifi(context)
                    startWifi(context.applicationContext)
                }
            }
        }
        fun action(success: () -> Unit) = object : WifiP2pManager.ActionListener {
            override fun onSuccess() { if (active && channel === direct) success() }
            override fun onFailure(reason: Int) = scanFailed()
        }
        manager.clearServiceRequests(direct, action {
            manager.addServiceRequest(direct, request, action {
                manager.discoverServices(direct, action { status = "Looking for V-Sense Wi-Fi Direct relays." })
            })
        })
    }

    fun connectWifi(peer: Peer) {
        val manager = wifi ?: return
        val direct = channel ?: return
        if (!mayOwnGroup || currentGroup != null || wifiPeers.none { it.address == peer.address }) return
        nextWifi = SystemClock.elapsedRealtime() + 20_000
        val config = WifiP2pConfig().apply {
            deviceAddress = peer.address
            wps.setup = WpsInfo.PBC
        }
        manager.connect(direct, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (channel === direct) status = "Connecting by Wi-Fi Direct. Approve Android's invitation if prompted."
            }
            override fun onFailure(reason: Int) {
                if (channel !== direct) return
                wifiPeers = wifiPeers.filterNot { it.address == peer.address }
                status = "Waiting for the saved Wi-Fi Direct relay."
                scan(Store.appContext)
            }
        })
    }

    private fun exchangeGroup(info: WifiP2pInfo, iface: String?) {
        if (!mayOwnGroup || iface.isNullOrBlank()) return
        val owner = info.groupOwnerAddress as? Inet4Address ?: return
        val key = "$iface/${owner.hostAddress}"
        if (currentGroup == key || wifiTask?.isActive == true) return
        val user = profile
        val relay = carrying
        val session = channel
        currentGroup = key
        wifiTask = jobScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val network = NetworkInterface.getByName(iface) ?: error("Direct interface is unavailable.")
                    val local = network.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull {
                        !it.isLoopbackAddress && !it.isLinkLocalAddress
                    } ?: error("Direct interface has no IPv4 address.")
                    if (info.isGroupOwner) {
                        check(local == owner) { "Wi-Fi Direct owner address does not match group interface." }
                        ServerSocket().use { server ->
                            groupSocket = server
                            server.reuseAddress = true
                            server.bind(InetSocketAddress(local, PORT))
                            server.soTimeout = 20000
                            server.accept().use { peer ->
                                groupPeer = peer
                                peer.soTimeout = 20000
                                exchangeDirect(user, relay, false, peer)
                            }
                        }
                    } else {
                        var completed = false
                        var last: Exception? = null
                        for (attempt in 0 until 5) {
                            try {
                                Socket().use { client ->
                                    groupSocket = client
                                    client.bind(InetSocketAddress(local, 0))
                                    client.connect(InetSocketAddress(owner, PORT), 2500)
                                    client.soTimeout = 20000
                                    exchangeDirect(user, relay, true, client)
                                }
                                completed = true
                                break
                            } catch (e: java.net.ConnectException) {
                                last = e
                                delay(700)
                            }
                        }
                        if (!completed) throw last ?: error("Wi-Fi Direct peer did not open its exchange socket.")
                    }
                }
                status = "Wi-Fi Direct exchange finished. Files may still be on their way."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (active) status = "Wi-Fi Direct exchange did not finish. Try reconnecting to the relay."
            } finally {
                if (channel === session) {
                    groupSocket = null
                    groupPeer = null
                    connectedRelay = false
                    currentGroup = null
                    wifiPeers = emptyList()
                    if (active && mayOwnGroup && session != null) wifi?.removeGroup(session, null)
                }
            }
        }
    }

    private suspend fun exchangeDirect(user: String, relay: Boolean, initiate: Boolean, socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        while (RadioPackets.exchange(user, relay, true, initiate, input, output)) {
            withContext(Dispatchers.Main) {
                connectedRelay = true
                status = "Wi-Fi Direct connected. Requests and replies exchange automatically."
            }
            delay(3000)
        }
    }

    private fun startBluetooth(app: Context) {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        if (!adapter.isEnabled) return
        val user = profile
        refreshBluetooth(app)
        btTask = jobScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    adapter.listenUsingRfcommWithServiceRecord("V-Sense Radio Files", rfcomm).use { server ->
                        bluetoothServer = server
                        while (isActive) {
                            server.accept().use { socket ->
                                bluetoothIn = socket
                                try { bluetoothExchange(user, socket, false) } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { withContext(Dispatchers.Main) { status = "Bluetooth exchange interrupted." } }
                                finally { bluetoothIn = null }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (active) status = "Bluetooth listener unavailable. Wi-Fi Direct is still available."
            }
        }
    }

    fun refreshBluetooth(context: Context) {
        if (Build.VERSION.SDK_INT >= 31 && !granted(context, Manifest.permission.BLUETOOTH_CONNECT)) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        bluetoothPeers = runCatching {
            adapter.bondedDevices.filter { it.type != BluetoothDevice.DEVICE_TYPE_LE }
                .map { Peer(it.address, it.name ?: "Paired Bluetooth device") }.sortedBy { it.label }
        }.getOrDefault(emptyList())
    }

    fun connectBluetooth(context: Context, peer: Peer) {
        if (!active || btClient?.isActive == true) return
        if (Build.VERSION.SDK_INT >= 31 && !granted(context, Manifest.permission.BLUETOOTH_CONNECT)) return
        val device: BluetoothDevice = context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices
            ?.firstOrNull { it.address == peer.address } ?: return
        val user = profile
        btClient = jobScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    device.createRfcommSocketToServiceRecord(rfcomm).use { socket ->
                        bluetoothOut = socket
                        bluetoothExchange(user, socket, true)
                    }
                }
                status = "Bluetooth exchange finished. Guardian delivery is confirmed in the mailbox."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (active) status = "Bluetooth exchange failed. Start Radio files on the paired device or the laptop bridge."
            } finally { bluetoothOut = null }
        }
    }

    private suspend fun bluetoothExchange(user: String, socket: BluetoothSocket, initiate: Boolean) {
        val timeout = jobScope.launch(Dispatchers.IO) { delay(45000); socket.closeSafely() }
        try {
            if (initiate) socket.connect()
            exchangeSocket(user, carrying, false, initiate, socket.inputStream, socket.outputStream)
        } finally { timeout.cancel() }
    }

    private fun exchangeSocket(user: String, relay: Boolean, direct: Boolean, initiate: Boolean,
                               input: java.io.InputStream, output: java.io.OutputStream) =
        RadioPackets.exchange(user, relay, direct, initiate, DataInputStream(input), DataOutputStream(output))

    fun stop(context: Context) {
        active = false
        carrying = false
        connectedRelay = false
        automation?.cancel()
        wifiTask?.cancel()
        btTask?.cancel()
        btClient?.cancel()
        listOf(groupSocket, groupPeer, bluetoothServer, bluetoothIn, bluetoothOut).forEach { it?.closeSafely() }
        closeWifi(context)
        nextWifi = 0; nextScan = 0; nextBluetooth = 0
        guardianWifiAttempts.clear()
        bluetoothPeers = emptyList()
        status = "Radio exchange paused."
    }

    private fun closeWifi(context: Context) {
        val manager = wifi
        val direct = channel
        receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        if (manager != null && direct != null) {
            runCatching { manager.stopPeerDiscovery(direct, null) }
            runCatching { manager.clearLocalServices(direct, null); manager.clearServiceRequests(direct, null) }
            if (mayOwnGroup) runCatching { manager.removeGroup(direct, null) }
        }
        if (Build.VERSION.SDK_INT >= 27) direct?.close()
        wifi = null; channel = null; receiver = null; service = null; discovery = null
        currentGroup = null; mayOwnGroup = false; wifiPeers = emptyList()
    }

    private fun Closeable.closeSafely() { runCatching { close() } }
}
