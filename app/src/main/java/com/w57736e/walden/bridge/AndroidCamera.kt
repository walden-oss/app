package com.w57736e.walden.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal class AndroidCamera(context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun stream(output: OutputStream, front: Boolean, single: Boolean, allowed: () -> Boolean) {
        val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it)
            .get(CameraCharacteristics.LENS_FACING) == facing } ?: error("Android camera is unavailable")
        val sizes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG).orEmpty()
        val size = sizes.filter { it.width <= 1280 && it.height <= 720 }
            .minByOrNull { kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480) }
            ?: error("Android camera has no small JPEG stream")
        val thread = HandlerThread("workspace-camera").apply { start() }
        val handler = Handler(thread.looper)
        val readyCamera = CompletableFuture<CameraDevice>()
        val readySession = CompletableFuture<CameraCaptureSession>()
        val frames = ArrayBlockingQueue<ByteArray>(1)
        try {
            ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2).use { reader ->
                reader.setOnImageAvailableListener({ source ->
                    source.acquireLatestImage()?.use { image ->
                        val plane = image.planes[0].buffer
                        if (plane.remaining() in 1..(8 * 1024 * 1024)) {
                            val jpeg = ByteArray(plane.remaining())
                            plane.get(jpeg)
                            frames.offer(jpeg)
                        }
                    }
                }, handler)
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!readyCamera.complete(camera)) camera.close()
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        readyCamera.completeExceptionally(IOException("Android camera disconnected"))
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        readyCamera.completeExceptionally(IOException("Android camera error $error"))
                    }
                }, handler)
                readyCamera.get(4, TimeUnit.SECONDS).use { camera ->
                    camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (!readySession.complete(session)) session.close()
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                            readySession.completeExceptionally(IOException("Android camera configuration failed"))
                        }
                    }, handler)
                    readySession.get(4, TimeUnit.SECONDS).use { session ->
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                            .apply { addTarget(reader.surface) }.build()
                        while (allowed()) {
                            val started = System.nanoTime()
                            session.capture(request, null, handler)
                            val jpeg = frames.poll(3, TimeUnit.SECONDS) ?: break
                            if (!allowed()) break
                            output.write(jpeg)
                            if (single) break
                            val remaining = 100L - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                            if (remaining > 0) Thread.sleep(remaining)
                        }
                    }
                }
            }
        } finally {
            readyCamera.cancel(false)
            readySession.cancel(false)
            thread.quitSafely()
        }
    }
}
