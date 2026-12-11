package com.survival.hybridmesh

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.util.Range
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvMeshStatus: TextView
    private lateinit var tvOpticalTelemetry: TextView
    private lateinit var tvZoomLabel: TextView
    private lateinit var seekBarZoom: SeekBar
    private lateinit var tvEventLog: TextView
    private lateinit var btnTransmitSos: Button
    private lateinit var btnShareApk: Button
    private lateinit var tvDirectionArrow: TextView
    private lateinit var tvTargetDistance: TextView
    private lateinit var tvTargetBearing: TextView

    private lateinit var torchTransmitter: OpticalTorchTransmitter
    private lateinit var meshRelayManager: OfflineMeshRelayManager
    private lateinit var apkPropagator: OfflineApkPropagator
    private lateinit var compassNavigator: OfflineCompassNavigator

    private var boundCamera: Camera? = null
    private var sosTransmitJob: Job? = null
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val requiredPermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }.toTypedArray()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            initializeHybridSystem()
        } else {
            appendLog("경고: 일부 권한이 거부되어 기능이 제한될 수 있습니다.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupUiListeners()

        torchTransmitter = OpticalTorchTransmitter(this)
        apkPropagator = OfflineApkPropagator(this)
        compassNavigator = OfflineCompassNavigator(this) { guidance ->
            runOnUiThread {
                tvDirectionArrow.rotation = guidance.relativeArrowAngle
                val isAligned = guidance.relativeArrowAngle <= 10f || guidance.relativeArrowAngle >= 350f
                tvDirectionArrow.setTextColor(if (isAligned) Color.parseColor("#34C759") else Color.parseColor("#FF9500"))
                tvTargetDistance.text = "목표 거리: ${guidance.formattedDistance}"
                tvTargetBearing.text = "방향: ${guidance.cardinalDirection} (${guidance.targetTrueBearing.toInt()}°) · 정면 기준 ${guidance.relativeArrowAngle.toInt()}°"
            }
        }

        if (hasAllPermissions()) {
            initializeHybridSystem()
        } else {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        tvMeshStatus = findViewById(R.id.tvMeshStatus)
        tvOpticalTelemetry = findViewById(R.id.tvOpticalTelemetry)
        tvZoomLabel = findViewById(R.id.tvZoomLabel)
        seekBarZoom = findViewById(R.id.seekBarZoom)
        tvEventLog = findViewById(R.id.tvEventLog)
        btnTransmitSos = findViewById(R.id.btnTransmitSos)
        btnShareApk = findViewById(R.id.btnShareApk)
        tvDirectionArrow = findViewById(R.id.tvDirectionArrow)
        tvTargetDistance = findViewById(R.id.tvTargetDistance)
        tvTargetBearing = findViewById(R.id.tvTargetBearing)
    }

    private fun setupUiListeners() {
        seekBarZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val targetZoom = (progress + 1).toFloat()
                val maxZoom = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 10.0f
                val appliedZoom = targetZoom.coerceAtMost(maxZoom)

                boundCamera?.cameraControl?.setZoomRatio(appliedZoom)
                tvZoomLabel.text = String.format(Locale.US, "%.1fx", appliedZoom)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnTransmitSos.setOnClickListener {
            if (sosTransmitJob?.isActive == true) {
                sosTransmitJob?.cancel()
                torchTransmitter.stop()
                btnTransmitSos.text = "SOS 좌표 발신 (플래시 + 메쉬)"
                appendLog("SOS 광학 송신 중지됨.")
                return@setOnClickListener
            }

            val (lat, lon) = getLastKnownGpsCoordinates()
            appendLog("SOS 발신 시작 -> 위도: %.5f, 경도: %.5f".format(lat, lon))

            if (::meshRelayManager.isInitialized) {
                val sosPacket = DisasterPacket(
                    latitude = lat,
                    longitude = lon,
                    sourceType = "LOCAL_SOS",
                    ttl = 5
                )
                meshRelayManager.broadcastOriginPacket(sosPacket)
            }

            sosTransmitJob = lifecycleScope.launch {
                btnTransmitSos.text = "송신 중... (탭하여 중지)"
                val payload32 = torchTransmitter.encodeGpsTo32BitPayload(lat, lon)
                torchTransmitter.transmit32BitPayload(
                    payload32Bit = payload32,
                    repeatCount = 3
                ) { current, total, _ ->
                    runOnUiThread {
                        btnTransmitSos.text = "플래시 송신 중 ($current/$total 비트)"
                    }
                }
                btnTransmitSos.text = "SOS 좌표 발신 (플래시 + 메쉬)"
                appendLog("광학 플래시 1사이클(3회 반복) 송신 완료.")
            }
        }

        btnShareApk.setOnClickListener {
            appendLog("오프라인 공유 채널로 APK 추출 및 전송 시작...")
            apkPropagator.shareApkViaSystemOfflineChannel()
        }
    }

    private fun initializeHybridSystem() {
        meshRelayManager = OfflineMeshRelayManager(
            context = applicationContext,
            localEndpointName = "Node_${Build.MODEL}",
            onPeerCountChanged = { count ->
                runOnUiThread {
                    tvMeshStatus.text = "MESH ACTIVE · 연결 기기 ${count}대"
                }
            },
            onPacketReceived = { packet, _ ->
                runOnUiThread {
                    appendLog("[메쉬 수신] (${packet.sourceType}) 위도:${"%.5f".format(packet.latitude)}, 경도:${"%.5f".format(packet.longitude)} (남은 홉:${packet.ttl})")
                    compassNavigator.setTargetCoordinates(packet.latitude, packet.longitude)
                }
            }
        )
        meshRelayManager.startMeshNode()
        compassNavigator.startNavigation()
        tvMeshStatus.text = "MESH ACTIVE · 연결 기기 0대"
        appendLog("Wi-Fi Direct / BLE 메쉬 및 위성 나침반 활성화 완료.")

        startOpticalCamera()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startOpticalCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        val analysisExecutor = Executors.newSingleThreadExecutor()

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val backCameraInfo = cameraProvider.availableCameraInfos.firstOrNull { info ->
                Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            val fpsRanges = backCameraInfo?.let {
                Camera2CameraInfo.from(it).getCameraCharacteristic(
                    CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
                )
            }
            val targetFpsRange = fpsRanges?.firstOrNull { it.lower == 60 && it.upper == 60 }
                ?: fpsRanges?.firstOrNull { it.upper == 60 }
                ?: Range(30, 30)

            val analysisBuilder = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)

            Camera2Interop.Extender(analysisBuilder).apply {
                setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetFpsRange)
                setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0.0f)
            }

            val imageAnalysis = analysisBuilder.build().also { analysis ->
                analysis.setAnalyzer(
                    analysisExecutor,
                    OpticalSignalAnalyzer(
                        onStatusUpdate = { contrast, isHigh, fps ->
                            runOnUiThread {
                                val stateStr = if (isHigh) "HIGH(1)" else "LOW(0)"
                                tvOpticalTelemetry.text = "OPTICAL RX · $stateStr · 대비:$contrast · ${fps}fps"
                            }
                        },
                        onPacketDecoded = { binary32Bit ->
                            handleDecodedOpticalSignal(binary32Bit)
                        }
                    )
                )
            }

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            try {
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalysis
                )
                boundCamera = camera
                torchTransmitter.activeCamera = camera

                val exposureRange = camera.cameraInfo.exposureState.exposureCompensationRange
                if (exposureRange.lower < 0) {
                    camera.cameraControl.setExposureCompensationIndex(exposureRange.lower)
                }

                val maxZoom = camera.cameraInfo.zoomState.value?.maxZoomRatio ?: 1.0f
                val initZoom = 10.0f.coerceAtMost(maxZoom)
                camera.cameraControl.setZoomRatio(initZoom)
                tvZoomLabel.text = String.format(Locale.US, "%.1fx", initZoom)

                appendLog("광학 수신기 가동: 타겟 FPS=${targetFpsRange}, 무한대 초점 고정 완료.")
            } catch (e: Exception) {
                appendLog("카메라 초기화 오류: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleDecodedOpticalSignal(binary32Bit: String) {
        val (lat, lon) = SurvivalPacketDecoder.decode32BitToGps(binary32Bit)

        runOnUiThread {
            appendLog("★ [광학 해독 성공!] 원거리 좌표 -> 위도:${"%.5f".format(lat)}, 경도:${"%.5f".format(lon)}")
            appendLog("-> 수신 좌표를 주변 메쉬망으로 자동 릴레이하고 나침반 안내를 시작합니다.")
            compassNavigator.setTargetCoordinates(lat, lon)
        }

        if (::meshRelayManager.isInitialized) {
            val gatewayPacket = DisasterPacket(
                latitude = lat,
                longitude = lon,
                sourceType = "OPTICAL_GATEWAY",
                ttl = 5
            )
            meshRelayManager.broadcastOriginPacket(gatewayPacket)
        }
    }

    @SuppressLint("MissingPermission")
    private fun getLastKnownGpsCoordinates(): Pair<Double, Double> {
        return try {
            val locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
            val gpsLoc = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (gpsLoc != null) {
                Pair(gpsLoc.latitude, gpsLoc.longitude)
            } else {
                Pair(36.38200, 127.39400)
            }
        } catch (e: SecurityException) {
            appendLog("위치 권한이 없어 기본 좌표를 사용합니다.")
            Pair(36.38200, 127.39400)
        }
    }

    private fun hasAllPermissions(): Boolean {
        return requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun appendLog(message: String) {
        val timestamp = timeFormat.format(Date())
        tvEventLog.append("[$timestamp] $message\n")
    }

    override fun onDestroy() {
        super.onDestroy()
        torchTransmitter.stop()
        if (::compassNavigator.isInitialized) {
            compassNavigator.stopNavigation()
        }
        if (::meshRelayManager.isInitialized) {
            meshRelayManager.stopMeshNode()
        }
    }
}
