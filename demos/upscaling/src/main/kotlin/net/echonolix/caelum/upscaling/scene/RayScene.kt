package net.echonolix.caelum.upscaling.scene

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*

internal enum class RayMode { OFF, RAW, DLSSD, FSR }

/** Both backends trace opaque triangles from the same BLAS, instanced by the TLAS.
 * Instance IDs are the material IDs in rays.hlsl, with 12 reserved for the moving box. */
internal object RayScene {
    const val INSTANCE_COUNT = 13
    const val INSTANCE_BYTES = 64
    const val CONSTANT_BYTES = 64
    const val INSTANCE_BUFFER_BYTES = INSTANCE_COUNT * INSTANCE_BYTES
    val captures = setOf(0, 16, 20, 24, 28, 31, 32, 40, 55, 63, 64, 65, 67, 71, 79, 80, 95, 96, 119)

    private val faces = intArrayOf(
        0, 2, 1, 2, 3, 1,  4, 5, 6, 6, 5, 7,
        0, 4, 2, 2, 4, 6,  1, 3, 5, 3, 7, 5,
        0, 1, 4, 4, 1, 5,  2, 6, 3, 3, 6, 7,
    )
    val vertices = FloatArray(faces.size * 3) { i ->
        if (faces[i / 3] and (1 shl (i % 3)) == 0) -1f else 1f
    }

    fun writeInstances(target: MemorySegment, frame: Frame, blas: Long) {
        require(blas != 0L && target.byteSize() >= INSTANCE_BUFFER_BYTES)
        // D3D12_RAYTRACING_INSTANCE_DESC and VkAccelerationStructureInstanceKHR
        // place a row-major 3x4 transform, two packed DWORDs and a GPU address here.
        fun box(id: Int, x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float) {
            val off = id.toLong() * INSTANCE_BYTES
            target.set(JAVA_FLOAT, off, sx)
            target.set(JAVA_FLOAT, off + 12, x)
            target.set(JAVA_FLOAT, off + 20, sy)
            target.set(JAVA_FLOAT, off + 28, y)
            target.set(JAVA_FLOAT, off + 40, sz)
            target.set(JAVA_FLOAT, off + 44, z)
            target.set(JAVA_INT, off + 48, id or (255 shl 24))
            target.set(JAVA_LONG, off + 56, blas)
        }
        target.asSlice(0, INSTANCE_BUFFER_BYTES.toLong()).fill(0)
        box(0, 0f, -0.1f, 5f, 5f, 0.1f, 7f)
        box(1, 0f, 2.3f, 10.1f, 5f, 2.5f, 0.1f)
        box(2, -4.5f, 2.3f, 5f, 0.1f, 2.5f, 7f)
        box(3, 4.5f, 2.3f, 5f, 0.1f, 2.5f, 7f)
        box(4, 0f, 4.75f, 5f, 5f, 0.1f, 7f)
        box(5, -1.55f, 4.54f, 4.5f, 0.36f, 0.05f, 2.6f)
        box(6, 1.55f, 4.54f, 4.5f, 0.36f, 0.05f, 2.6f)
        box(7, -3.2f, 1.6f, 5.2f, 0.36f, 1.6f, 0.45f)
        box(8, -2.1f, 0.53f, 6.7f, 0.73f, 0.53f, 0.57f)
        box(9, 0.15f, 1.1f, 8.4f, 0.37f, 1.1f, 0.4f)
        box(10, 2.45f, 0.43f, 5.4f, 0.92f, 0.43f, 0.86f)
        box(11, 3.1f, 1.45f, 7.4f, 0.24f, 1.45f, 0.31f)
        box(12, frame.boxAt(frame.id), 1.35f, 3.5f, 0.44f, 0.44f, 0.30f)
    }

    fun constants(frame: Frame, samples: Int): FloatArray =
        frame.constants(false).copyOf(CONSTANT_BYTES / 4).also {
            it[14] = Float.fromBits(frame.id)
            it[15] = Float.fromBits(samples)
        }
}

/** Extra images in u3..u7 order. The reference has display resolution. */
internal class RayLayers<T>(
    val diffuse: T,
    val specular: T,
    val normals: T,
    val distance: T,
    val reference: T,
) {
    val bindings = listOf(diffuse, specular, normals, distance, reference)

    fun <R> map(convert: (T) -> R) = RayLayers(
        convert(diffuse), convert(specular), convert(normals), convert(distance), convert(reference),
    )
}
