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

import com.jme3.post.SceneProcessor
import com.jme3.profile.AppProfiler
import com.jme3.renderer.RenderManager
import com.jme3.renderer.ViewPort
import com.jme3.renderer.queue.RenderQueue
import com.jme3.texture.FrameBuffer
import com.jme3.texture.Image
import com.jme3.util.BufferUtils
import org.wysko.midis2jam2.util.logger
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

private const val BYTES_PER_PIXEL = 4
private const val DEFAULT_POOL_DEPTH = 24
private const val MAX_POOL_BYTES = 256L * 1024 * 1024
private const val MIN_POOL_DEPTH = 3 // one buffer is retained by the writer to fill gaps

open class SinkInitializeError(message: String) : Exception(message)

/** What to do when the encoder holds every buffer in the pool and the render thread wants another one. */
internal enum class BackpressurePolicy {
    /** Wait for the encoder to hand a buffer back. Captures every frame, but paces rendering to encoder speed. */
    Block,

    /** Discard the frame and keep rendering. Keeps the performance smooth; the encoder misses frames instead. */
    Drop,
}

internal class VideoCaptureProcessor(
    private val sink: (width: Int, height: Int) -> FrameSink,
    private val frameLimit: Int,
    private val backpressure: BackpressurePolicy = BackpressurePolicy.Block,
    private val requestedPoolDepth: Int = DEFAULT_POOL_DEPTH,
    /**
     * Which output frame slot the performance currently occupies, or `null` to treat every captured frame as the
     * next slot. Sequential numbering is only correct when the simulation clock is locked to the output frame
     * rate, as it is offline under [FixedStepTimer]; in realtime the render loop runs at display rate and the
     * slot has to come from the performance clock instead, so that a hitch costs a duplicated frame rather than
     * shifting everything after it out of sync with the audio.
     */
    private val frameClock: (() -> Int)? = null,
) : SceneProcessor {

    /** @property gap slots preceding [index] that were never captured, to be filled by holding the last frame. */
    private class PendingFrame(val index: Int, val gap: Int, val buffer: ByteBuffer)

    private lateinit var renderManager: RenderManager
    private var initialized = false

    private var free: ArrayBlockingQueue<ByteBuffer>? = null
    private var pending: ArrayBlockingQueue<PendingFrame>? = null
    private var writer: Thread? = null
    private var resolvedSink: FrameSink? = null
    private var poolDepth = 0

    var width: Int = 0
        private set
    var height: Int = 0
        private set

    @Volatile
    var framesCaptured: Int = 0
        private set

    /**
     * Output frame slots committed to the timeline: captured frames plus the gaps that will be filled by
     * duplication. This, not [framesCaptured], is how much of the performance the video covers.
     */
    @Volatile
    var framesCommitted: Int = 0
        private set

    /**
     * Frames the render thread skipped because the encoder held every buffer. Only ever nonzero under
     * [BackpressurePolicy.Drop].
     */
    @Volatile
    var framesDropped: Int = 0
        private set

    /** Frames written by holding a previous frame over a slot the render thread never captured. */
    @Volatile
    var framesDuplicated: Int = 0
        private set

    @Volatile
    var failure: Throwable? = null
        private set

    @Volatile
    private var finished = false

    override fun initialize(renderManager: RenderManager, viewPort: ViewPort) {
        this.renderManager = renderManager
        width = viewPort.camera.width
        height = viewPort.camera.height
        initialized = true

        val sink: FrameSink
        try {
            sink = sink(width, height).also { resolvedSink = it }
        } catch (e: SinkInitializeError) {
            failure = e
            return
        }

        val frameBytes = width.toLong() * height * BYTES_PER_PIXEL
        poolDepth = requestedPoolDepth
            .coerceAtMost((MAX_POOL_BYTES / frameBytes).toInt())
            .coerceAtLeast(MIN_POOL_DEPTH)
        if (poolDepth < requestedPoolDepth) {
            logger().debug(
                "Pool depth capped at $poolDepth (asked for $requestedPoolDepth) " +
                    "to stay under ${MAX_POOL_BYTES / (1024 * 1024)} MB of direct memory"
            )
        }

        val free = ArrayBlockingQueue<ByteBuffer>(poolDepth)
        // One spare slot, so finish()'s poison pill never waits on the writer draining a frame first.
        val pending = ArrayBlockingQueue<PendingFrame>(poolDepth + 1)
        repeat(poolDepth) { free.put(BufferUtils.createByteBuffer(frameBytes.toInt())) }
        this.free = free
        this.pending = pending

        logger().debug(
            "Capturing $width x $height, pool depth $poolDepth ($backpressure), $frameLimit frames"
        )

        writer = Thread {
            var held: ByteBuffer? = null // last frame written, retained so gaps can be filled without a copy
            try {
                while (true) {
                    val frame = pending.take()
                    if (frame.index < 0) break // poison pill
                    if (failure == null) {
                        try {
                            // Nothing to hold yet means a gap before the very first capture; pad with this frame,
                            // since no earlier content exists.
                            val fill = held ?: frame.buffer
                            for (offset in frame.gap downTo 1) {
                                sink.write(frame.index - offset, fill)
                                framesDuplicated++
                            }
                            sink.write(frame.index, frame.buffer)
                        } catch (e: Exception) {
                            failure = e
                        }
                    }
                    // Retain this frame to fill later gaps, recycling whichever buffer it displaces.
                    val displaced = held
                    held = frame.buffer
                    displaced?.let {
                        it.clear()
                        free.put(it)
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                held?.let {
                    it.clear()
                    free.put(it)
                }
            }
        }.apply {
            name = "video-export-writer"
            isDaemon = false // non-daemon: Ensure the last frames are processed, even if render process has gone
            start()
        }
    }

    override fun postFrame(out: FrameBuffer?) {
        if (finished || framesCommitted >= frameLimit || failure != null) return
        val free = free ?: return
        val pending = pending ?: return

        val slot = frameClock?.invoke()?.coerceAtLeast(0) ?: framesCommitted
        // Still inside a slot already committed: the performance clock hasn't advanced far enough to need
        // another frame, so skip the readback entirely rather than capture one we would only throw away.
        if (slot < framesCommitted) return
        // Cap the gap so a clock jump (a seek, a long stall, the window being dragged) can't make the writer
        // emit an unbounded burst of duplicates, and so the timeline never runs past frameLimit.
        val gap = (slot - framesCommitted).coerceAtMost(frameLimit - framesCommitted - 1)
        val index = framesCommitted + gap

        val buffer = when (backpressure) {
            // Leave framesCommitted alone on a drop: the next successful capture sees these slots as a gap and
            // fills them by duplication, which is what keeps the video length locked to the performance.
            BackpressurePolicy.Block -> free.take()
            BackpressurePolicy.Drop -> free.poll() ?: run {
                framesDropped++
                return
            }
        }
        buffer.clear()
        renderManager.renderer.readFrameBufferWithFormat(out, buffer, Image.Format.BGRA8)
        pending.put(PendingFrame(index, gap, buffer))
        framesCaptured++
        framesCommitted = index + 1
    }

    fun finish() {
        if (finished) return
        finished = true
        val pending = pending
        val writer = writer
        if (pending != null && writer != null) {
            pending.put(PendingFrame(-1, 0, ByteBuffer.allocate(0)))
            writer.join()
        }
        runCatching { resolvedSink?.close() }.onFailure { if (failure == null) failure = it }
    }

    override fun reshape(viewPort: ViewPort, w: Int, h: Int) {
        if (initialized && (w != width || h != height)) {
            logger().warn("Render surface resized to $w x $h mid-export; frames will be malformed")
        }
    }

    override fun isInitialized(): Boolean = initialized

    override fun preFrame(tpf: Float) = Unit

    override fun postQueue(queue: RenderQueue?) = Unit

    override fun cleanup() = finish()

    override fun setProfiler(profiler: AppProfiler?) = Unit
}

internal fun RenderManager.lastEnabledPostView(): ViewPort =
    postViews.lastOrNull { it.isEnabled } ?: error("No enabled post view to capture from")
