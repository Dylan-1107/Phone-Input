package app.phoneinput.ui

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FloatingMicArtTest {
    @Test fun warmWaveWithBlueRimTravelsOutwardThenClears() {
        val art = FloatingMicArt()
        fun line(age: Float, voice: Float, live: Boolean = true): IntArray {
            val strip = ImageBitmap(FloatingMicArt.GLOW_RADIUS + 1, 1)
            art.draw(Canvas(strip), 0f, false, live, 1f, voice, age)
            val pixels = strip.toPixelMap()
            return IntArray(strip.width) { pixels[it, 0].toArgb() }
        }
        val early = line(0.15f, 0f)
        val late = line(0.44f, 0f)
        fun peak(row: IntArray) = (60 until row.size).maxBy { row[it] ushr 24 }
        val rim = peak(late)
        assertTrue(peak(early) < 90 && rim > 120)
        assertTrue((late[rim] and 255) > (late[rim] shr 16 and 255))
        assertTrue((late[rim - 12] and 255) < (late[rim - 12] shr 16 and 255))
        assertTrue((line(0.44f, 1f)[rim] ushr 24) > (late[rim] ushr 24))
        assertTrue(line(0.8f, 0f).drop(60).all { it == 0 })
        assertTrue(line(0.44f, 1f, live = false).drop(29).all { it == 0 })
    }

    @Test fun waveformAndGlowRenderAtRestAndDuringCapture() {
        val art = FloatingMicArt()
        fun render(offset: Float, live: Boolean, seconds: Float, voice: Float = 1f): BufferedImage {
            val image = ImageBitmap(384, 384)
            val canvas = Canvas(image)
            canvas.translate(192f, 192f)
            canvas.scale(2f, 2f)
            art.draw(canvas, offset, disabled = false, live = live, seconds = seconds, voice = voice)
            val px = image.toPixelMap()
            val result = BufferedImage(384, 384, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until 384) for (x in 0 until 384) result.setRGB(x, y, px[x, y].toArgb())
            return result
        }
        val dock = render(14f, false, 0f)
        val idle = render(0f, false, 0f)
        val live = render(0f, true, 0.6f)
        val later = render(0f, true, 1.7f)
        fun BufferedImage.alphaAt(x: Int) = getRGB(x, 192) ushr 24
        assertEquals(0, idle.alphaAt(252))
        val quiet = render(0f, true, 0.6f, 0f)
        val speech = render(0f, true, 0.6f, 0.5f)
        assertTrue(quiet.alphaAt(280) < speech.alphaAt(280) && speech.alphaAt(280) < live.alphaAt(280))
        assertEquals(0, quiet.alphaAt(330))
        assertTrue(live.alphaAt(330) > 0)
        assertTrue(live.alphaAt(252) > live.alphaAt(300) && live.alphaAt(300) > live.alphaAt(342))
        assertTrue(live.alphaAt(342) > 0 && live.alphaAt(370) > 0)
        assertTrue((248..342).all { live.alphaAt(it) > 0 })
        assertTrue(live.getRGB(170, 162) != later.getRGB(170, 162))
        fun BufferedImage.bar(x: Int) = (getRGB(x, 192) shr 16 and 255) < 80
        assertEquals(6, (137..247).count { idle.bar(it) && !idle.bar(it - 1) })
        assertEquals(6, (193..247).count { dock.bar(it) && !dock.bar(it - 1) })

        val sheet = BufferedImage(1248, 768, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        for (row in 0..1) {
            val y = row * 384
            g.composite = java.awt.AlphaComposite.Src
            g.color = if (row == 0) java.awt.Color(0x171C28) else java.awt.Color(0xF6F7FA)
            g.fillRect(0, y, sheet.width, 384)
            g.composite = java.awt.AlphaComposite.SrcOver.derive(0.4f)
            g.drawImage(dock, -192, y, null)
            g.composite = java.awt.AlphaComposite.SrcOver.derive(0.8f)
            for ((i, image) in listOf(idle, live, later).withIndex()) g.drawImage(image, 96 + i * 384, y, null)
        }
        g.dispose()
        assertEquals(0xF6F7FA, sheet.getRGB(0, 384) and 0xFFFFFF)
        ImageIO.write(sheet, "png", File("build/reports/floating-mic.png").apply { parentFile.mkdirs() })
    }
}
