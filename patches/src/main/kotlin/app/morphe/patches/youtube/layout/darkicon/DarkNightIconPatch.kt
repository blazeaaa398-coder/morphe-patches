package app.morphe.patches.youtube.layout.darkicon

import app.morphe.patcher.patch.resourcePatch
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

/** Brave/Phone night gradient stops, by canvas height fraction. */
private fun bosGradientColor(frac: Double): Int {
    val f = frac.coerceIn(0.0, 1.0)
    fun lerp(a: Int, b: Int, t: Double) = (a + (b - a) * t).toInt()
    val v = if (f < 0.5) lerp(0x38, 0x26, f * 2) else lerp(0x26, 0x14, (f - 0.5) * 2)
    return (0xff shl 24) or (v shl 16) or (v shl 8) or v
}

private fun bosResize(src: BufferedImage, w: Int, h: Int): BufferedImage {
    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.drawImage(src, 0, 0, w, h, null)
    g.dispose()
    return out
}

private fun bosEncode(img: BufferedImage): ByteArray {
    val baos = ByteArrayOutputStream()
    ImageIO.write(img, "png", baos)
    return baos.toByteArray()
}

/**
 * Transparent red play only, HQ supersampled: near-white (baked white
 * background and the white triangle) fades to transparent so the
 * Brave/Phone gradient background shows through everywhere behind the
 * red play, filling the whole icon to the mask edges with no frame or
 * inner square. Red play keeps original size and colour.
 */
private fun bosNightPlay(src: BufferedImage, canvas: Int, insetX: Double, insetY: Double): BufferedImage {
    val up = bosResize(src, src.width * 2, src.height * 2)
    for (y in 0 until up.height) {
        for (x in 0 until up.width) {
            val c = up.getRGB(x, y)
            val a = c ushr 24
            if (a == 0) continue
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            val lo = minOf(r, g, b)
            val hi = maxOf(r, g, b)
            val sat = hi - lo
            var wgt = ((lo - 130) / 60.0).coerceIn(0.0, 1.0) *
                (1 - (sat / 60.0).coerceIn(0.0, 1.0))
            wgt = wgt * wgt * (3 - 2 * wgt)
            if (wgt <= 0.0) continue
            val na = (a * (1 - wgt)).toInt().coerceIn(0, 255)
            up.setRGB(x, y, (na shl 24) or (c and 0xffffff))
        }
    }
    val placedW = maxOf(1, (canvas * (1 - 2 * insetX)).toInt())
    val placedH = maxOf(1, (canvas * (1 - 2 * insetY)).toInt())
    val scaled = bosResize(up, placedW, placedH)
    val out = BufferedImage(canvas, canvas, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.drawImage(scaled, (canvas - placedW) / 2, (canvas - placedH) / 2, null)
    g.dispose()
    return out
}

private fun bosNightLegacy(play: BufferedImage, canvas: Int): BufferedImage {
    val out = BufferedImage(canvas, canvas, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until canvas) {
        val c = bosGradientColor(y.toDouble() / canvas)
        for (x in 0 until canvas) out.setRGB(x, y, c)
    }
    val g = out.createGraphics()
    g.drawImage(play, 0, 0, null)
    g.dispose()
    return out
}

/**
 * BOS YouTube night launcher icon, like Brave: red play at original
 * size/colour on the Brave/Phone dark gradient filling the whole icon
 * to the mask edges, white triangle shows the gradient. Day untouched.
 * Cosmetic only: no network, permissions, trackers or data collection.
 */
@Suppress("unused")
val youTubeDarkNightIconPatch = resourcePatch(
    name = "Dark night app icon",
    description = "In dark mode the launcher icon is the red play on a dark grey " +
        "gradient filling the whole icon, like the Phone icon; the white triangle " +
        "shows the gradient. Day icon untouched.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_YOUTUBE)
    execute {
        decode("res/mipmap*", "res/drawable*")
        val res = this["res"]
        val icons = linkedSetOf<Pair<String, String>>()
        document("AndroidManifest.xml").use { manifest ->
            val elements = manifest.getElementsByTagName("*")
            for (i in 0 until elements.length) {
                val element = elements.item(i) as org.w3c.dom.Element
                for (attr in listOf("android:icon", "android:roundIcon")) {
                    val value = element.getAttribute(attr)
                    val match = Regex("@(mipmap|drawable)/(.+)").matchEntire(value)
                    if (match != null) icons.add(match.groupValues[1] to match.groupValues[2])
                }
            }
        }
        if (icons.isNotEmpty()) {
            val densities = listOf(
                "mdpi" to 108, "hdpi" to 162, "xhdpi" to 216,
                "xxhdpi" to 324, "xxxhdpi" to 432,
            )
            val gradientXml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<shape xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
                "android:shape=\"rectangle\">\n" +
                "    <gradient android:type=\"linear\" android:angle=\"270\" " +
                "android:startColor=\"#ff383838\" android:centerColor=\"#ff262626\" " +
                "android:centerY=\"0.5\" android:endColor=\"#ff141414\" />\n</shape>\n"
            File(res, "drawable-night").mkdirs()
            File(res, "drawable-night/bos_yt_icon_background_night.xml").writeText(gradientXml)
            var done = 0
            for ((type, name) in icons) {
                val dirs = res.listFiles().orEmpty()
                    .filter { it.isDirectory && (it.name == type || it.name.startsWith("$type-")) }
                    .filter { !it.name.contains("-night") }
                    .sortedByDescending { it.name.contains("anydpi") }
                val source = dirs.map { File(it, "$name.xml") }
                    .firstOrNull { it.isFile && it.readText().contains("<adaptive-icon") }
                    ?: continue
                val text = source.readText()
                fun layer(tag: String): String? =
                    Regex("<$tag\\b[^>]*(?:/>|>.*?</$tag>)", RegexOption.DOT_MATCHES_ALL)
                        .find(text)?.value
                var foreground = layer("foreground") ?: continue
                fun inset(attr: String): Double {
                    val v = Regex("android:$attr=\"([0-9.]+)(%|dp)\"")
                        .find(foreground) ?: return 0.0
                    val n = v.groupValues[1].toDoubleOrNull() ?: return 0.0
                    return (if (v.groupValues[2] == "%") n / 100 else n / 108)
                        .coerceIn(0.0, 0.4)
                }
                val insetX = maxOf(inset("insetLeft"), inset("inset"))
                val insetY = maxOf(inset("insetTop"), inset("inset"))
                try {
                    val fgRef = Regex(
                        "android:drawable=\"@(mipmap|drawable)/([^\"]+)\"",
                    ).find(foreground)
                    if (fgRef != null) {
                        val fgType = fgRef.groupValues[1]
                        val fgName = fgRef.groupValues[2]
                        val fgDirs = res.listFiles().orEmpty()
                            .filter {
                                it.isDirectory && !it.name.contains("-night") &&
                                    (it.name == fgType || it.name.startsWith("$fgType-") ||
                                        it.name.startsWith("drawable-") ||
                                        it.name.startsWith("mipmap-"))
                            }
                        var best: BufferedImage? = null
                        for (dir in fgDirs) {
                            for (ext in listOf("png", "webp")) {
                                val f = File(dir, "$fgName.$ext")
                                if (f.isFile) {
                                    val img = ImageIO.read(f)
                                    if (img != null && (best == null || img.width > best.width)) best = img
                                }
                            }
                        }
                        if (best != null) {
                            for ((density, size) in densities) {
                                val play = bosNightPlay(best, size, insetX, insetY)
                                File(res, "drawable-night-$density").mkdirs()
                                File(res, "drawable-night-$density/bos_yt_play_night.png")
                                    .writeBytes(bosEncode(play))
                                File(res, "$type-night-$density").mkdirs()
                                File(res, "$type-night-$density/$name.png")
                                    .writeBytes(bosEncode(bosNightLegacy(play, size)))
                            }
                            foreground =
                                "<foreground android:drawable=\"@drawable/bos_yt_play_night\" />"
                        }
                    }
                } catch (ignored: Exception) {
                    // Cosmetic: fall back to copied foreground on gradient.
                }
                val nightDir = if (type == "mipmap") "mipmap-night-anydpi" else "drawable-night-anydpi"
                val nightIcon =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                        "<adaptive-icon xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                        "    <background android:drawable=\"@drawable/bos_yt_icon_background_night\" />\n" +
                        "    " + foreground + "\n" +
                        "</adaptive-icon>\n"
                File(res, nightDir).mkdirs()
                File(res, "$nightDir/$name.xml").writeText(nightIcon)
                for (dir in dirs) {
                    if (!dir.name.contains("anydpi")) continue
                    val combo = type + "-night-" + dir.name.removePrefix("$type-")
                    if (combo == nightDir) continue
                    File(res, combo).mkdirs()
                    File(res, "$combo/$name.xml").writeText(nightIcon)
                }
                val bgRef = Regex(
                    "<background\\b[^>]*android:drawable=\"@(mipmap|drawable)/([^\"]+)\"",
                ).find(text)
                if (bgRef != null) {
                    val bgType = bgRef.groupValues[1]
                    val bgName = bgRef.groupValues[2]
                    File(res, "$bgType-night").mkdirs()
                    File(res, "$bgType-night/$bgName.xml").writeText(gradientXml)
                }
                done++
            }
            if (done == 0) {
                File(res, "drawable-night/bos_yt_icon_background_night.xml").delete()
            }
        }
    }
}
