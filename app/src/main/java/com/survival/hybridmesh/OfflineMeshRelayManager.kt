package com.survival.hybridmesh

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class OfflineMeshRelayManager(
    context: Context,
    private val localEndpointName: String,
    private val onPeerCountChanged: (Int) -> Unit = {},
    private val onPacketReceived: (packet: DisasterPacket, fromEndpointId: String) -> Unit
) {
    companion object {
        private const val SERVICE_ID = "com.survival.hybrid.mesh.v1"
        private val MESH_STRATEGY = Strategy.P2P_CLUSTER
    }

    private val connectionsClient = Nearby.getConnectionsClient(context)
    private val connectedEndpoints = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val seenPacketIds = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun startMeshNode() {
        startAdvertising()
        startDiscovery()
    }

    fun stopMeshNode() {
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
        connectionsClient.stopAllEndpoints()
        connectedEndpoints.clear()
        onPeerCountChanged(0)
    }

    fun broadcastOriginPacket(packet: DisasterPacket) {
        if (seenPacketIds.add(packet.packetId)) {
            sendToAllPeers(packet, excludeEndpointId = null)
        }
    }

    private fun startAdvertising() {
        val options = AdvertisingOptions.Builder().setStrategy(MESH_STRATEGY).build()
        connectionsClient.startAdvertising(localEndpointName, SERVICE_ID, connectionLifecycleCallback, options)
    }

    private fun startDiscovery() {
        val options = DiscoveryOptions.Builder().setStrategy(MESH_STRATEGY).build()
        connectionsClient.startDiscovery(SERVICE_ID, endpointDiscoveryCallback, options)
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!connectedEndpoints.contains(endpointId)) {
                connectionsClient.requestConnection(localEndpointName, endpointId, connectionLifecycleCallback)
            }
        }

        override fun onEndpointLost(endpointId: String) {}
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            connectionsClient.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                connectedEndpoints.add(endpointId)
            } else {
                connectedEndpoints.remove(endpointId)
            }
            onPeerCountChanged(connectedEndpoints.size)
        }

        override fun onDisconnected(endpointId: String) {
            connectedEndpoints.remove(endpointId)
            onPeerCountChanged(connectedEndpoints.size)
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            val packet = DisasterPacket.fromBytes(bytes) ?: return

            if (!seenPacketIds.add(packet.packetId)) return

            onPacketReceived(packet, endpointId)

            if (packet.ttl > 1) {
                val relayedPacket = packet.copy(ttl = packet.ttl - 1)
                sendToAllPeers(relayedPacket, excludeEndpointId = endpointId)
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    private fun sendToAllPeers(packet: DisasterPacket, excludeEndpointId: String?) {
        val targets = connectedEndpoints.filter { it != excludeEndpointId }
        if (targets.isEmpty()) return
        connectionsClient.sendPayload(targets, Payload.fromBytes(packet.toBytes()))
    }
}