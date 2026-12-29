package com.sobbify.filmforge.framer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** The bundled models, run on the phone with ONNX Runtime. Nothing leaves the device. */
class OnnxVision(context: Context) : VisionModel {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
    private val assets = context.assets

    private fun load(name: String) =
        environment.createSession(assets.open("models/$name").use { it.readBytes() }, options)

    private val objects = load("nanodet.onnx")
    private val faces = load("yunet.onnx")
    private val salient: OrtSession? = runCatching { load("u2netp.onnx") }.getOrNull()

    private fun buffer(side: Int) =
        ByteBuffer.allocateDirect(3 * side * side * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    // Reused for every frame.
    private val objectInput = buffer(NanoDet.SIDE)
    private val faceInput = buffer(YuNet.SIDE)
    private val salientInput by lazy { buffer(U2Net.SIDE) }

    private class Output(val name: String, val shape: LongArray, val values: FloatArray)

    private fun run(session: OrtSession, input: FloatBuffer, side: Int): List<Output> {
        val shape = longArrayOf(1, 3, side.toLong(), side.toLong())
        return OnnxTensor.createTensor(environment, input, shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                session.outputNames.mapIndexed { i, name ->
                    val value = result.get(i) as OnnxTensor
                    val floats = value.floatBuffer
                    Output(name, value.info.shape, FloatArray(floats.remaining()).also { floats.get(it) })
                }
            }
        }
    }

    override fun detect(picture: Picture): List<Subject> {
        val box = Letterbox(picture, NanoDet.SIDE)
        Tensors.fill(picture, box, objectInput, NanoDet.MEAN, NanoDet.STD, bgr = true)
        val out = run(objects, objectInput, NanoDet.SIDE)
        // Larger grids come from finer strides.
        fun levels(width: Long) = out.filter { it.shape.last() == width }.sortedByDescending { it.values.size }.map { it.values }
        val found = NanoDet.decode(levels(80), levels(32), box)

        val faceBox = Letterbox(picture, YuNet.SIDE)
        Tensors.fill(picture, faceBox, faceInput, YuNet.MEAN, YuNet.STD, bgr = true)
        val raw = run(faces, faceInput, YuNet.SIDE).associate { it.name to it.values }
        fun named(prefix: String) = listOf(8, 16, 32).map { raw.getValue("${prefix}_$it") }
        return YuNet.attach(found, YuNet.decode(named("cls"), named("obj"), named("bbox"), named("kps"), faceBox))
    }

    override fun saliency(picture: Picture): Saliency? {
        val session = salient ?: return null
        val box = Letterbox(picture, U2Net.SIDE)
        Tensors.fill(picture, box, salientInput, U2Net.MEAN, U2Net.STD, bgr = false)
        val shape = longArrayOf(1, 3, U2Net.SIDE.toLong(), U2Net.SIDE.toLong())
        return OnnxTensor.createTensor(environment, salientInput, shape).use { tensor ->
            // Only the first output is the finished map; the rest are intermediate.
            session.run(mapOf(session.inputNames.first() to tensor), setOf(session.outputNames.first())).use { result ->
                U2Net.decode((result.get(0) as OnnxTensor).floatBuffer, box)
            }
        }
    }

    override fun close() {
        objects.close()
        faces.close()
        salient?.close()
        options.close()
    }
}
