package com.scan3d.structura

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.*
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.google.ar.core.Session
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** ARCore owns repeating requests while active. Only one-shot AF START/CANCEL is issued. */
internal class SharedFocusCamera(private val context: Context, private val ar: Session) {
    private val thread=HandlerThread("StructuraCameraControl").apply { start() }
    private val handler=Handler(thread.looper)
    private val shared=ar.sharedCamera
    private var device: CameraDevice?=null
    private var capture: CameraCaptureSession?=null
    private val activated=AtomicBoolean(false)
    private var closed=false
    private var opening=false
    private var latestRequest: CaptureRequest?=null
    private var pending: ((Result<Unit>)->Unit)?=null
    private var lockedLens: Float?=null
    private var lockedSensorTimestamp=0L
    private val closedLatch=CountDownLatch(1)
    private var stableLockedFrames=0
    private var stablePassiveFrames=0
    private var lockTriggered=false
    private var lockAttempts=0
    private var lastTriggerMs=0L
    @Volatile var state="auto"
        private set
    @Volatile var autofocusState: Int?=null
        private set
    @Volatile var lensDistance: Float?=null
        private set
    @Volatile var lensMoving=false
        private set
    @Volatile var lastResultMs=0L
        private set

    private val callback=object: CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            // Save ARCore's actual idle request; never replay a START on every frame.
            if(request.get(CaptureRequest.CONTROL_AF_TRIGGER)!=CaptureRequest.CONTROL_AF_TRIGGER_START &&
               request.get(CaptureRequest.CONTROL_AF_TRIGGER)!=CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)latestRequest=request
            autofocusState=result.get(CaptureResult.CONTROL_AF_STATE)
            lensDistance=result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            lensMoving=result.get(CaptureResult.LENS_STATE)==CaptureResult.LENS_STATE_MOVING
            lastResultMs=SystemClock.elapsedRealtime()
            if(!lensMoving && autofocusState in listOf(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
                CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED))stablePassiveFrames++ else stablePassiveFrames=0
            if(state=="fixed" && result.get(CaptureResult.CONTROL_AF_MODE) !in
                listOf(CaptureResult.CONTROL_AF_MODE_OFF,CaptureResult.CONTROL_AF_MODE_EDOF))state="changed"
            if(state=="locking") {
                // CONTINUOUS_VIDEO can lose passive focus between the last metadata
                // result and START. CANCEL the unfocused lock and retry within the
                // same deadline; never leave START frozen in NOT_FOCUSED_LOCKED.
                if(lockTriggered && autofocusState==CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED &&
                    lastResultMs-lastTriggerMs>=100 && lockAttempts<3) {
                    try {
                        trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                        lockTriggered=false;stablePassiveFrames=0;stableLockedFrames=0
                    } catch(e: Exception) {
                        val done=pending;pending=null;state="auto";done?.invoke(Result.failure(e))
                    }
                }
                if(!lockTriggered)armLockWhenFocused()
                if(lockTriggered && autofocusState==CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED && !lensMoving) {
                    stableLockedFrames++
                    if(stableLockedFrames>=3) {
                        lockedLens=lensDistance;lockedSensorTimestamp=result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L;state="locked"
                        val done=pending;pending=null;done?.invoke(Result.success(Unit))
                    }
                } else stableLockedFrames=0
            } else if(state=="locked") {
                val changed=lockedLens?.let { old -> lensDistance?.let { kotlin.math.abs(it-old)>maxOf(.08f,old*.04f) } } ?: false
                if(autofocusState!=CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || lensMoving || changed)state="changed"
            }
        }
    }

    /** Called with ARCore paused. ready() must resume ARCore on its GL producer thread. */
    @SuppressLint("MissingPermission")
    fun open(ready: ()->Unit, failed: (Exception)->Unit) {
        handler.post {
            try {
                val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val cb=object: CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) {
                        opening=false
                        if(closed){d.close();return}
                        device=d
                        try {
                            val surfaces=shared.arCoreSurfaces
                            val initial=d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                surfaces.forEach { addTarget(it) }
                                set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            }
                            val sessionCb=object: CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    if(closed){s.close();return}
                                    capture=s
                                    // This is the only repeating request we create, BEFORE ARCore resumes.
                                    s.setRepeatingRequest(initial.build(),callback,handler)
                                }
                                override fun onActive(s: CameraCaptureSession) {
                                    if(!closed && activated.compareAndSet(false,true))ready()
                                }
                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    failed(IllegalStateException("Shared camera configuration failed"))
                                }
                            }
                            d.createCaptureSession(surfaces,shared.createARSessionStateCallback(sessionCb,handler),handler)
                        } catch(e: Exception){failed(e)}
                    }
                    override fun onDisconnected(d: CameraDevice) { opening=false;d.close();failed(IllegalStateException("Camera disconnected")) }
                    override fun onError(d: CameraDevice,error: Int) { opening=false;d.close();failed(IllegalStateException("Camera error $error")) }
                    override fun onClosed(d: CameraDevice) { closedLatch.countDown();if(closed)thread.quitSafely() }
                }
                opening=true
                manager.openCamera(ar.cameraConfig.cameraId,shared.createARDeviceStateCallback(cb,handler),handler)
            } catch(e: Exception) { opening=false;failed(e) }
        }
    }
    fun arResumed() { shared.setCaptureCallback(callback,handler) }

    fun lock(done: (Result<Unit>)->Unit) {
        handler.post {
            if(closed){done(Result.failure(IllegalStateException("Camera closed")));return@post}
            if(state=="locked"){done(Result.success(Unit));return@post}
            if(pending!=null){done(Result.failure(IllegalStateException("Focus operation already running")));return@post}
            val mode=latestRequest?.get(CaptureRequest.CONTROL_AF_MODE)
            if(mode==CaptureRequest.CONTROL_AF_MODE_OFF || mode==CaptureRequest.CONTROL_AF_MODE_EDOF) {
                state="fixed";done(Result.success(Unit));return@post
            }
            try {
                check(SystemClock.elapsedRealtime()-lastResultMs<700) { "Camera metadata is not ready" }
                state="locking";pending=done;stableLockedFrames=0;lockTriggered=false;lockAttempts=0
                // A reopened shared camera can retain a locked HAL AF state from
                // the preceding session. Clear that inherited lock before waiting
                // for passive focus; otherwise START is never armed.
                if(autofocusState==CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                   autofocusState==CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) {
                    trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                    stablePassiveFrames=0
                }
                armLockWhenFocused()
                handler.postDelayed({
                    val waiting=pending
                    if(waiting!=null && waiting===done) {
                        android.util.Log.w("SharedFocusCamera","Focus not confirmed: AF=$autofocusState, lensMoving=$lensMoving, triggered=$lockTriggered")
                        pending=null;state="auto"
                        runCatching { trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL) }
                        waiting(Result.failure(IllegalStateException("فوکوس روی سوژه تثبیت نشد؛ نشانگر را روی سوژه نگه دارید و دوباره ضبط را بزنید.")))
                    }
                },4000)
            } catch(e: Exception) { pending=null;state="auto";done(Result.failure(e)) }
        }
    }

    private fun armLockWhenFocused() {
        // In CONTINUOUS_VIDEO, START immediately freezes the current AF state.
        // Do not freeze a passive scan/unfocused result just because Record was tapped.
        if(state!="locking" || stablePassiveFrames<3 || lensMoving || autofocusState !in listOf(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED))return
        try {
            trigger(CaptureRequest.CONTROL_AF_TRIGGER_START);lockTriggered=true
            lockAttempts++;lastTriggerMs=SystemClock.elapsedRealtime()
        } catch(e: Exception) {
            val done=pending;pending=null;state="auto";done?.invoke(Result.failure(e))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun trigger(value: Int) {
        val d=device ?: error("Camera closed")
        val s=capture ?: error("Camera session not ready")
        val actual=latestRequest ?: error("Camera request not available")
        val builder=d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        shared.arCoreSurfaces.forEach { builder.addTarget(it) }
        for(key in actual.keys) {
            val typed=key as CaptureRequest.Key<Any>
            actual.get(typed)?.let { builder.set(typed,it) }
        }
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER,value)
        s.capture(builder.build(),callback,handler)
    }
    fun unlock() {
        handler.post {
            pending?.invoke(Result.failure(IllegalStateException("Focus operation cancelled")));pending=null
            runCatching { trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL) }
            lockedLens=null;stableLockedFrames=0;state="auto"
        }
    }
    fun invalidateLock() { handler.post { state="changed" } }
    fun captureAllowed(now: Long, sensorTimestamp: Long): Boolean = now-lastResultMs<700 && !lensMoving &&
        (state=="fixed" || (state=="locked" && sensorTimestamp>=lockedSensorTimestamp))

    /** Pause ARCore first. CameraDevice close callback needs only the camera handler. */
    fun close() {
        handler.post {
            closed=true
            pending?.invoke(Result.failure(IllegalStateException("Camera closed")));pending=null
            runCatching { capture?.close() };capture=null
            if(device==null && !opening) { closedLatch.countDown();thread.quitSafely() }
            else { runCatching { device?.close() };device=null }
            if(closedLatch.count==0L)thread.quitSafely()
        }
        closedLatch.await(2,TimeUnit.SECONDS)
    }
}
