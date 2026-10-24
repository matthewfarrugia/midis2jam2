/*
 * Copyright (C) 2026 Jacob Wysko
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see https://www.gnu.org/licenses/.
 */

package org.wysko.midis2jam2.export

import com.jme3.app.Application
import com.jme3.app.SimpleApplication
import com.jme3.app.state.AbstractAppState
import com.jme3.renderer.ViewPort
import org.wysko.midis2jam2.manager.BaseManager
import org.wysko.midis2jam2.manager.PlaybackManager
import org.wysko.midis2jam2.manager.PlaybackManager.Companion.time
import org.wysko.midis2jam2.util.logger
import java.io.File
import kotlin.math.floor
import kotlin.time.DurationUnit

internal class VideoExportAppState(
    private val audioFile: File,
    private val settings: ExportSettings,
    private val totalFrames: Int,
    private val onProgress: (frame: Int, total: Int) -> Unit = { _, _ -> },
    private val onComplete: (outputFile: File, frames: Int) -> Unit = { _, _ -> },
    private val onError: (Throwable) -> Unit = {},
) : BaseManager() {

    private lateinit var processor: VideoCaptureProcessor
    private lateinit var captureViewPort: ViewPort

    private var lastReportedFrame = -1
    private var isStopping = false

    private val outputFile = File(settings.outputFilepath)

    fun attachTo(app: SimpleApplication) {
        // Offline only: pinning the simulation clock to the frame rate is what makes every frame capturable, but
        // it also decouples the performance from wall clock, which realtime recording must not do.
        if (!settings.isRealtime) app.setTimer(FixedStepTimer(settings.framesPerSecond))

        processor = VideoCaptureProcessor(
            sink = { renderWidth, renderHeight ->
                FfmpegSink(
                    outputFile,
                    renderWidth,
                    renderHeight,
                    audioFile,
                    framesPerSecond = settings.framesPerSecond,
                )
            },
            frameLimit = totalFrames,
            backpressure = when {
                // Blocking on the encoder would pace the render loop to ffmpeg and ruin the live view.
                settings.isRealtime -> BackpressurePolicy.Drop
                else -> BackpressurePolicy.Block
            },
            frameClock = when {
                settings.isRealtime -> ::currentFrameSlot
                else -> null
            },
        )
        captureViewPort = app.renderManager.lastEnabledPostView()
        captureViewPort.addProcessor(processor)
        app.stateManager.attach(this)

        logger().debug(
            "Exporting $totalFrames frames at ${settings.framesPerSecond} fps, " +
                "${settings.width}x${settings.height}, " +
                "${if (settings.isRealtime) "realtime" else "offline"}, to ${outputFile.absolutePath}"
        )
    }

    /**
     * The output frame slot the performance currently occupies. Frame 0 is the start of the intro, which is where
     * [OfflineAudioRenderer] also starts the audio bounce, so keying frames to this clock holds video and audio
     * together however unevenly the renderer delivers frames.
     */
    private fun currentFrameSlot(): Int {
        val elapsed = app.time + PlaybackManager.introLength
        return floor(elapsed.toDouble(DurationUnit.SECONDS) * settings.framesPerSecond).toInt()
    }

    override fun update(tpf: Float) {
        if (isStopping) return

        processor.failure?.let { cause ->
            isStopping = true
            logger().error("Frame writer failed; aborting export", cause)
            processor.finish()
            onError(cause)
            application.stop()
            return
        }

        val committed = processor.framesCommitted
        if (committed != lastReportedFrame) {
            lastReportedFrame = committed
            onProgress(committed, totalFrames)
        }

        if (committed >= totalFrames) {
            isStopping = true
            processor.finish()
            logger().debug(
                "Export complete: exported ${outputFile.absolutePath} ($committed frames, " +
                    "${processor.framesDuplicated} duplicated, ${processor.framesDropped} dropped)"
            )
            onComplete(outputFile, committed)
            application.stop() // force stop if video recording is done
        }
    }

    override fun cleanup(app: Application?) {
        if (isInitialized) {
            captureViewPort.removeProcessor(processor)
        }
        processor.finish()
        super.cleanup(app)
    }
}
