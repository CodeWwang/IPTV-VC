package com.fnos.iptv.tv.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import kotlin.math.PI
import kotlin.math.sin

/** The origin is at the centre of a 112-unit square. All drawing resources are reused. */
internal class SignalArt {
    private val backdrop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 56f, intArrayOf(
            0xF0091D38.toInt(), 0xED061329.toInt(), 0xD3061024.toInt(),
            0x541A52AB, 0x00163C96
        ), floatArrayOf(0f, .39f, .60f, .68f, 1f), Shader.TileMode.CLAMP)
    }
    private val orbit = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beam = SweepGradient(0f, 0f,
        intArrayOf(0x003F30C2, 0x003F30C2, 0xA73C48F8.toInt(), 0xFF148FFF.toInt(),
            0xFF00E9FF.toInt(), 0xFFB9FFFA.toInt()),
        floatArrayOf(0f, .29f, .52f, .73f, .92f, 1f))
    private val echo = SweepGradient(0f, 0f,
        intArrayOf(0x005F32EF, 0x005F32EF, 0xA6733AFF.toInt(), 0xFFC076FF.toInt(), 0xFFF5DAFF.toInt()),
        floatArrayOf(0f, .47f, .74f, .94f, 1f))
    private val bright = glow(0xBA00EBFF.toInt(), 13f)
    private val violet = glow(0xB09447FF.toInt(), 10f)
    private val core = glow(0x7A008DFF, 27f)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-4f, -10f, 9f, 12f, 0xFFFFFFFF.toInt(),
            0xFF77EDFF.toInt(), Shader.TileMode.CLAMP)
    }
    private val play = Path().apply {
        moveTo(-8f, -9.4f)
        quadTo(-8f, -14.1f, -3.9f, -11.8f)
        lineTo(12.1f, -2.55f)
        quadTo(16.45f, 0f, 12.1f, 2.55f)
        lineTo(-3.9f, 11.8f)
        quadTo(-8f, 14.1f, -8f, 9.4f)
        close()
    }

    private fun glow(color: Int, radius: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, radius, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    private fun trail(canvas: Canvas, shader: Shader, halo: Paint, radius: Float, length: Float,
                      width: Float, angle: Float, reverse: Boolean) {
        canvas.save()
        canvas.rotate(angle)
        if (reverse) canvas.scale(1f, -1f)
        orbit.shader = shader
        orbit.strokeWidth = width * 2.9f
        orbit.alpha = 38
        canvas.drawArc(-radius, -radius, radius, radius, 360f - length, length, false, orbit)
        orbit.strokeWidth = width
        orbit.alpha = 255
        canvas.drawArc(-radius, -radius, radius, radius, 360f - length, length, false, orbit)
        orbit.shader = null
        canvas.translate(radius, 0f)
        canvas.drawCircle(0f, 0f, 13f, halo)
        tip.color = if (reverse) 0xFFF8ECFF.toInt() else 0xFFE3FFFF.toInt()
        canvas.drawCircle(0f, 0f, width * .82f, tip)
        canvas.restore()
    }

    fun draw(canvas: Canvas, phase: Float) {
        val wave = sin(phase * 2.0 * PI).toFloat()
        val breath = .5f + .5f * wave
        canvas.drawCircle(0f, 0f, 56f, backdrop)
        orbit.color = 0x3D62BBFF
        orbit.strokeWidth = .9f
        canvas.drawCircle(0f, 0f, 35f, orbit)
        orbit.color = 0x2560B1F9
        canvas.drawCircle(0f, 0f, 27f, orbit)
        // Expanding pulse fades out completely before the next cycle.
        val pulse = (phase * 2f) % 1f
        orbit.color = 0xFF4ABFFF.toInt()
        orbit.alpha = (58 * sin(PI * pulse)).toInt()
        canvas.drawCircle(0f, 0f, 38f + 13f * pulse, orbit)
        trail(canvas, beam, bright, 35f, 255f, 3.7f, -41f + phase * 720f + 16f * wave, false)
        trail(canvas, echo, violet, 27f, 190f, 2.45f, 139f - phase * 360f - 12f * wave, true)
        core.alpha = (155 + 90 * breath).toInt()
        canvas.drawCircle(0f, 0f, 27f, core)
        canvas.save()
        val size = .96f + .08f * breath
        canvas.scale(size, size)
        canvas.drawPath(play, mark)
        canvas.restore()
    }
}
