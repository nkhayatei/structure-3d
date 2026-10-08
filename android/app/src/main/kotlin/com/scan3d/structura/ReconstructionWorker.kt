package com.scan3d.structura

import android.app.Service
import android.content.*
import android.os.*
import android.os.Process
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicLong
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ReconstructionCancelledException : RuntimeException("بازسازی لغو شد؛ عکس‌ها و مدل‌های قبلی محفوظ‌اند.")

/** One dedicated, same-UID process per reconstruction. Never kills the UI process. */
object ReconstructionWorker {
    private val main = Handler(Looper.getMainLooper())
    private val sequence = AtomicLong()
    @Volatile private var active: Job? = null

    @Synchronized fun begin(context: Context): Job {
        check(active == null) { "A reconstruction is already running" }
        return Job(context.applicationContext,(context as? android.app.Activity)?.window).also { active = it }
    }
    fun cancel(): Boolean = active?.cancel() ?: false
    @Synchronized private fun release(job: Job) { if (active === job) active = null }

    class Job internal constructor(private val context: Context,private val window: android.view.Window?) : AutoCloseable {
        private var addedScreenFlag=false
        init {
            main.post {
                if(window!=null && window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON==0) {
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    addedScreenFlag=true
                }
            }
        }
        private val id = UUID.randomUUID().toString()
        private val result = CompletableFuture<File>()
        @Volatile private var cancelled = false
        @Volatile private var workerPid = 0
        private var bound = false
        private var output: File? = null
        private var phase: (String) -> Unit = {}
        private var progress: (Int, Int) -> Unit = { _, _ -> }
        private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.data.getString("id") == id) {
                when (message.what) {
                    2 -> {
                        workerPid = message.data.getInt("pid")
                        check(workerPid > 0 && workerPid != Process.myPid())
                        if (cancelled) Process.killProcess(workerPid)
                    }
                    3 -> if (!cancelled) phase(message.data.getString("phase") ?: "")
                    4 -> if (!cancelled) progress(message.arg1, message.arg2)
                    5 -> if (!cancelled) runCatching {
                        val expected=checkNotNull(output)
                        val returned=message.data.getString("output")?.let { name ->
                            require(name.matches(Regex("openmvs-[0-9]+")))
                            File(expected.parentFile,name).canonicalFile.also {
                                require(it.parentFile==expected.parentFile.canonicalFile && it.isDirectory)
                            }
                        } ?: expected
                        result.complete(returned)
                    }.onFailure { result.completeExceptionally(it) }
                    6 -> if (!cancelled) result.completeExceptionally(
                        IllegalStateException(message.data.getString("error")))
                }
            }
            true
        })
        private var request = Bundle()
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                try {
                    binder.linkToDeath({ stopped() }, 0)
                    Messenger(binder).send(Message.obtain(null, 1).also {
                        it.data = request; it.replyTo = replies
                    })
                } catch (e: Exception) { result.completeExceptionally(e) }
            }
            override fun onServiceDisconnected(name: ComponentName) { stopped() }
            override fun onBindingDied(name: ComponentName) { stopped() }
            override fun onNullBinding(name: ComponentName) {
                result.completeExceptionally(IllegalStateException("Reconstruction worker is unavailable"))
            }
        }
        private fun stopped() {
            result.completeExceptionally(if (cancelled) ReconstructionCancelledException()
                else IllegalStateException("پردازش بازسازی متوقف شد؛ عکس‌ها محفوظ‌اند."))
        }
        fun ensureActive() { if (cancelled) throw ReconstructionCancelledException() }
        fun cancel(): Boolean {
            if (result.isDone) return false
            cancelled = true
            val pid = workerPid
            if (pid > 0 && pid != Process.myPid()) Process.killProcess(pid)
            return true
        }
        fun run(directory: File, size: Float, openMvs: Boolean = false,
                planar: Boolean = false, head: Boolean = false,
                environment: Boolean = false,
                mobileSurface: Boolean = false,
                openMvsResolution: Int = 960,
                recoverFrom: String? = null,
                onPhase: (String) -> Unit = {}, onProgress: (Int, Int) -> Unit = { _, _ -> }): File {
            check(Looper.myLooper() != Looper.getMainLooper()) { "Wait for reconstruction off the UI thread" }
            ensureActive()
            require(openMvsResolution in 320..1920)
            val stamp = sequence.updateAndGet { previous -> maxOf(System.currentTimeMillis(), previous + 1) }
            output = File(directory, if (openMvs) "openmvs-$stamp" else "reconstruction_$stamp")
            phase = onPhase; progress = onProgress
            request = Bundle().apply {
                putString("id", id); putString("scan", directory.name)
                putString("output", output!!.name); putFloat("size", size)
                putBoolean("openMvs", openMvs); putBoolean("planar", planar); putBoolean("head", head)
                putBoolean("environment", environment)
                putBoolean("mobileSurface", mobileSurface)
                putInt("openMvsResolution",openMvsResolution)
                putString("recoverFrom", recoverFrom)
            }
            main.post {
                if (cancelled) { stopped(); return@post }
                try {
                    bound = context.bindService(Intent(context, ReconstructionService::class.java),
                        connection, Context.BIND_AUTO_CREATE)
                    if (!bound) result.completeExceptionally(IllegalStateException("Cannot bind reconstruction worker"))
                } catch (e: Exception) { result.completeExceptionally(e) }
            }
            try {
                val file = result.get()
                ensureActive()
                return file
            } catch (e: ExecutionException) {
                if (cancelled) {
                    output?.takeIf { it.isDirectory }?.let {
                        File(it, "reconstruction_status.json").writeText("{\"phase\":\"cancelled\"}")
                        if (openMvs) File(it, "openmvs_status.json").writeText("{\"phase\":\"cancelled\"}")
                    }
                    throw ReconstructionCancelledException()
                }
                val failure=e.cause as? Exception ?: IllegalStateException(e.cause)
                output?.takeIf { it.isDirectory }?.let { out ->
                    val status=org.json.JSONObject().put("phase","failed").put("error",failure.message)
                    File(out,"reconstruction_status.json").writeText(status.toString())
                    if(openMvs)File(out,"openmvs_status.json").writeText(status.toString())
                }
                throw failure
            }
        }
        override fun close() {
            main.post {
                if (bound) { context.unbindService(connection); bound = false }
                if(addedScreenFlag) {
                    window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    addedScreenFlag=false
                }
            }
            release(this)
        }
    }
}

/** Native libraries and their heaps are confined to :reconstruction. */
class ReconstructionService : Service() {
    private var running = false
    @Volatile private var finished = false
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what != 1 || (running && !finished)) return@Handler true
        running = true
        finished = false
        val data = message.data
        val reply = message.replyTo
        fun send(what: Int, values: Bundle = Bundle(), a: Int = 0, b: Int = 0) {
            values.putString("id", data.getString("id"))
            runCatching { reply.send(Message.obtain(null, what, a, b).also { it.data = values }) }
        }
        send(2, Bundle().apply { putInt("pid", Process.myPid()) })
        Thread {
            try {
                val scan = checkNotNull(data.getString("scan"))
                require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
                val directory = File(filesDir, scan).canonicalFile
                require(directory.parentFile == filesDir.canonicalFile && directory.isDirectory)
                val outputName = checkNotNull(data.getString("output"))
                require(outputName.matches(Regex("(openmvs-|reconstruction_)[0-9]+")))
                val output = File(directory, outputName)
                check(!output.exists())
                var returnedOutput=output
                if (data.getBoolean("openMvs")) {
                    require(SavedCaptureStorage.kind(directory) == "object")
                    returnedOutput=OpenMvsReconstructor.reconstruct(directory, data.getFloat("size"), this,
                        maxResolution=data.getInt("openMvsResolution",960),
                        onPhase = { send(3, Bundle().apply { putString("phase", it) }) },
                        outputDirectory = output,
                        mobileSurface = data.getBoolean("mobileSurface"),
                        planarSurfaces = data.getBoolean("planar"),
                        recoverSource = data.getString("recoverFrom")?.let {
                            require(it.matches(Regex("openmvs-[0-9]+")))
                            File(directory,it)
                        })
                } else if(data.getBoolean("environment")) {
                    check(output.mkdir())
                    val input=ByteBuffer.wrap(File(directory,"environment_meshing_input.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                    require(input.int==0x31564e45)
                    val count=input.int
                    require(count in 0..2_000_000 && input.capacity()==36+count*24)
                    val bounds=FloatArray(7){input.float}
                    val points=FloatArray(count*3){input.float}
                    val origins=FloatArray(count*3){input.float}
                    val mesh=if(count==0)ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0x53544d31).putInt(0).putInt(0).putInt(0).array()
                    else {
                        require(bounds.all {it.isFinite()} && bounds[6]>0)
                        PointMesher.init(bounds[0],bounds[1],bounds[2],bounds[3],bounds[4],bounds[5],bounds[6])
                        PointMesher.addPoints(points,count,origins)
                        PointMesher.extractMesh()
                    }
                    File(output,"photo_mesh.stm1").writeBytes(mesh)
                    val cloud=ByteBuffer.allocate(12+count*12).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0x53544331).putInt(count).putInt(0)
                    for(point in points)cloud.putFloat(point)
                    File(output,"photo_cloud.stc1").writeBytes(cloud.array())
                    File(output,"reconstruction_status.json").writeText("{\"phase\":\"complete\"}")
                } else {
                    PhotoReconstructor.reconstruct(directory, data.getFloat("size"),
                        object : PhotoReconstructor.Progress {
                            override fun onProgress(completed: Int, total: Int) { send(4, a = completed, b = total) }
                        }, output, data.getBoolean("planar"), data.getBoolean("head"), context = this)
                    File(output, "reconstruction_status.json").writeText("{\"phase\":\"complete\"}")
                }
                finished = true
                send(5,Bundle().apply { if(data.getBoolean("openMvs"))putString("output",returnedOutput.name) })
            } catch (e: Throwable) {
                finished = true
                send(6, Bundle().apply { putString("error", e.message ?: "Reconstruction failed") })
            }
        }.start()
        true
    })
    override fun onBind(intent: Intent): IBinder = messenger.binder
    override fun onUnbind(intent: Intent): Boolean {
        // Also stops work if the owning application disappears. A later job gets
        // a fresh process, without old native threads or memory allocations.
        if (!finished) Process.killProcess(Process.myPid())
        return false
    }
}
