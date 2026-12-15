package net.echonolix.caelum.upscaling.scene

/** Row-major matrices for row vectors. The demo looks along +Z with D3D [0, 1] depth. */
internal class Camera(frame: Frame) {
    private val sx = 2f * frame.focal / frame.input.width
    private val sy = 2f * frame.focal / frame.input.height
    private val a = Scene.FAR / (Scene.FAR - Scene.NEAR)
    private val b = -Scene.NEAR * a
    private val delta = frame.cameraAt(frame.id) - frame.cameraAt(frame.previous)

    val view = floatArrayOf(
        1f, 0f, 0f, 0f,  0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,  -frame.cameraAt(frame.id), -1.35f, 0f, 1f,
    )
    val projection = floatArrayOf(
        sx, 0f, 0f, 0f,  0f, sy, 0f, 0f,
        0f, 0f, a, 1f,  0f, 0f, b, 0f,
    )
    val inverseProjection = floatArrayOf(
        1f / sx, 0f, 0f, 0f,  0f, 1f / sy, 0f, 0f,
        0f, 0f, 0f, 1f / b,  0f, 0f, 1f, -a / b,
    )
    val clipToPrevious = clipTranslation(delta)
    val previousToClip = clipTranslation(-delta)

    private fun clipTranslation(dx: Float) = floatArrayOf(
        1f, 0f, 0f, 0f,  0f, 1f, 0f, 0f,
        dx * sx / b, 0f, 1f, 0f,  -a * dx * sx / b, 0f, 0f, 1f,
    )
}
