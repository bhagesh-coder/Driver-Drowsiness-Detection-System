package com.example.arduinoreceiver

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity(), DrowsinessListener {

    private lateinit var statusDisplay: TextView
    private lateinit var connectButton: Button
    private lateinit var dataLog: TextView
    private lateinit var drowsinessStatus: TextView
    private lateinit var awakeButton: Button
    private lateinit var restartButton: Button
    private lateinit var previewView: PreviewView
    private lateinit var startButton: Button

    private lateinit var cameraExecutor: java.util.concurrent.ExecutorService
    private lateinit var drowsinessProcessor: DrowsinessProcessor
    private var cameraProviderFuture: ListenableFuture<ProcessCameraProvider>? = null
    private val CAMERA_PERMISSION = Manifest.permission.CAMERA

    private val TAG = "BT_Drowsiness_App"
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val DEVICE_NAME = "HC-05"
    private lateinit var bluetoothAdapter: BluetoothAdapter
    private var connectedThread: ConnectedThread? = null
    private var isBluetoothConnected = false

    private var isAlerting = false
    private var awakeTimer: CountDownTimer? = null
    private val ALERT_COUNTDOWN_TIME = 5000L
    private val INTERVAL = 1000L

    private val requestAllPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.entries.all { it.value }
        if (granted) {
            updateStatus("Permissions granted. Initializing...")
            initBluetooth()
            startCameraAndDrowsinessDetection()
        } else {
            Toast.makeText(this, "Permissions denied. App limited.", Toast.LENGTH_LONG).show()
            updateStatus("Error: Permissions denied.")
            connectButton.isEnabled = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusDisplay = findViewById(R.id.tvStatus)
        connectButton = findViewById(R.id.btnConnect)
        dataLog = findViewById(R.id.tvLog)
        drowsinessStatus = findViewById(R.id.tvDrowsinessStatus)
        awakeButton = findViewById(R.id.btnImAwake)
        restartButton = findViewById(R.id.btnRestart)
        previewView = findViewById(R.id.viewFinder)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        startButton = findViewById(R.id.btnStart)
        startButton.isVisible = false

        cameraExecutor = Executors.newSingleThreadExecutor()
        drowsinessProcessor = DrowsinessProcessor(this)
        drowsinessProcessor.initialize(applicationContext)

        connectButton.setOnClickListener {
            if (isBluetoothConnected) cancelConnection() else startConnection()
        }
        awakeButton.setOnClickListener { userPressedAwake() }
        restartButton.setOnClickListener { restartCameraAndMotor() }

        startButton.setOnClickListener {
            connectedThread?.write("M")
            updateLog("Sent: M (Motor START via Start Button)")
            startButton.isVisible = false
        }

        updateStatus(getString(R.string.status_disconnected))
        drowsinessStatus.text = "Alert Status: Awake"
        dataLog.text = getString(R.string.log_placeholder)
        awakeButton.isVisible = false
        restartButton.isVisible = false

        checkAllPermissions()
    }

    override fun onDestroy() {
        super.onDestroy()
        drowsinessProcessor.close()
        cameraExecutor.shutdown()
        try {
            if (!cameraExecutor.awaitTermination(1, TimeUnit.SECONDS)) {
                Log.w(TAG, "Camera executor did not terminate.")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun checkAllPermissions() {
        val permissions = mutableListOf<String>().apply {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.BLUETOOTH)
                add(Manifest.permission.BLUETOOTH_ADMIN)
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        val allGranted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            initBluetooth()
            startCameraAndDrowsinessDetection()
        } else {
            requestAllPermissions.launch(permissions.toTypedArray())
        }
    }

    private fun initBluetooth() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        if (manager == null) {
            updateStatus("Error: Bluetooth not supported.")
            connectButton.isEnabled = false
            return
        }
        bluetoothAdapter = manager.adapter
    }

    private fun startConnection() {
        if (!bluetoothAdapter.isEnabled) {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }

        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            updateStatus("Permission missing.")
            return
        }

        val device = bluetoothAdapter.bondedDevices.find { it.name == DEVICE_NAME }
        if (device == null) {
            updateStatus("HC-05 not paired. Please pair first.")
            return
        }

        updateStatus("Connecting to HC-05...")
        ConnectThread(device).start()
    }

    private fun cancelConnection() {
        connectedThread?.cancel()
        connectedThread = null
        isBluetoothConnected = false
        updateStatus(getString(R.string.status_disconnected))
        connectButton.text = getString(R.string.button_connect)
        startButton.isVisible = false
        if (isAlerting) cancelAlert()
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun startCameraAndDrowsinessDetection() {
        if (ContextCompat.checkSelfPermission(this, CAMERA_PERMISSION)
            != PackageManager.PERMISSION_GRANTED
        ) return

        cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture!!.addListener({
            try {
                val cameraProvider = cameraProviderFuture!!.get()
                val preview = Preview.Builder().build()

                previewView.surfaceProvider?.let { preview.setSurfaceProvider(it) }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(cameraExecutor, drowsinessProcessor) }

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    imageAnalysis
                )

            } catch (e: Exception) {
                Log.e(TAG, "Camera binding failed", e)
                Toast.makeText(this, "Camera failed. Check Logcat.", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDrowsinessDetected() {
        if (isAlerting) return
        isAlerting = true
        drowsinessStatus.text =
            if (isBluetoothConnected) "⚠️ DRIVER DROWSY!" else "⚠️ DROWSY (BT OFF)"
        awakeButton.isVisible = true

        connectedThread?.write("B")
        updateLog("Sent: B (Buzzer ON)")

        startCountdownTimer()
    }

    override fun onStatusUpdate(status: String, message: String) {
        runOnUiThread {
            drowsinessStatus.text = "$status: $message"
        }
    }

    private fun startCountdownTimer() {
        awakeTimer?.cancel()
        awakeTimer = object : CountDownTimer(ALERT_COUNTDOWN_TIME, INTERVAL) {
            override fun onTick(millisUntilFinished: Long) {
                val sec = millisUntilFinished / 1000
                awakeButton.text = "I’m Awake ($sec)"
            }

            override fun onFinish() {
                isAlerting = false
                awakeButton.isVisible = false
                awakeButton.text = "I’m Awake"
                drowsinessStatus.text = "Safety Override: Stopped"

                connectedThread?.write("F")
                updateLog("Sent: F (Auto OFF)")

                connectedThread?.write("S")
                updateLog("Sent: S (Motor STOP)")

                restartButton.isVisible = true

                 startButton.isVisible = false
                restartButton.isVisible = false

                pauseCameraAnalysis()
            }
        }.start()
    }

    private fun userPressedAwake() {
        if (!isAlerting) return
        awakeTimer?.cancel()
        isAlerting = false
        drowsinessStatus.text = "Alert Status: Awake"
        awakeButton.isVisible = false
        awakeButton.text = "I’m Awake"

        connectedThread?.write("A")
        updateLog("Sent: A (Buzzer OFF manually)")
    }

    private fun restartCameraAndMotor() {
        restartButton.isVisible = false
        startCameraAndDrowsinessDetection()
        connectedThread?.write("M")
        updateLog("Sent: M (Motor ON after restart)")
        drowsinessStatus.text = "Alert Status: Awake"
    }

    private fun pauseCameraAnalysis() {
        cameraProviderFuture?.get()?.unbindAll()
    }

    private fun cancelAlert() {
        awakeTimer?.cancel()
        isAlerting = false
        awakeButton.isVisible = false
        awakeButton.text = "I’m Awake"
    }

    private fun updateStatus(status: String) {
        runOnUiThread { statusDisplay.text = status }
    }

    private fun updateLog(message: String) {
        runOnUiThread {
            dataLog.append("\n$message")
            dataLog.post {
                val scroll =
                    (dataLog.layout?.getLineTop(dataLog.lineCount) ?: 0) - dataLog.height
                dataLog.scrollTo(0, if (scroll > 0) scroll else 0)
            }
        }
    }

    private inner class ConnectThread(private val device: BluetoothDevice) : Thread() {
        private var socket: BluetoothSocket? = null

        init {
            try {
                if (ActivityCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                } else {
                    runOnUiThread { updateStatus("Bluetooth permission missing (CONNECT).") }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Socket creation failed", e)
            }
        }

        override fun run() {
            try {
                if (ActivityCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.BLUETOOTH_SCAN
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    bluetoothAdapter.cancelDiscovery()
                }

                socket?.connect()
                manageConnectedSocket(socket!!)

            } catch (se: SecurityException) {
                runOnUiThread { updateStatus("SecurityException: Permission missing.") }
                Log.e(TAG, "Security exception during connect()", se)

            } catch (e: IOException) {
                runOnUiThread { updateStatus("Connection failed.") }
                Log.e(TAG, "Connect failed", e)
                try {
                    socket?.close()
                } catch (_: IOException) {}
            }
        }

        fun cancel() {
            try {
                socket?.close()
            } catch (_: IOException) {}
        }
    }

    private fun manageConnectedSocket(socket: BluetoothSocket) {
        connectedThread = ConnectedThread(socket).apply { start() }
        isBluetoothConnected = true
        runOnUiThread {
            updateStatus("Connected to HC-05 ✅")
            connectButton.text = getString(R.string.button_disconnect)
            startButton.isVisible = true
        }
    }

    private inner class ConnectedThread(private val socket: BluetoothSocket) : Thread() {
        private val inStream: InputStream = socket.inputStream
        private val outStream: OutputStream = socket.outputStream
        private val buffer = ByteArray(1024)

        override fun run() {
            val handler = Handler(Looper.getMainLooper())
            while (true) {
                try {
                    val bytes = inStream.read(buffer)
                    val msg = String(buffer, 0, bytes)
                    handler.post { updateLog("[Received] ${msg.trim()}") }
                } catch (e: IOException) {
                    runOnUiThread { cancelConnection() }
                    break
                }
            }
        }

        fun write(message: String) {
            if (ActivityCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT
                ) != PackageManager.PERMISSION_GRANTED
            ) return

            try {
                outStream.write(message.toByteArray())
                outStream.flush()
                Log.d(TAG, "Sent: $message")
            } catch (e: IOException) {
                Log.e(TAG, "Write failed", e)
                runOnUiThread { updateLog("Write failed: ${e.message}") }
            }
        }

        fun cancel() {
            try {
                socket.close()
            } catch (e: IOException) {
                Log.e(TAG, "Socket close failed", e)
            }
        }
    }
}
