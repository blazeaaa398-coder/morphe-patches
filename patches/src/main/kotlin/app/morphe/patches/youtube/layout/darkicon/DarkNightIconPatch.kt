package app.morphe.patches.youtube.layout.darkicon

import app.morphe.patcher.patch.listDecodableFiles
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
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
val youTubeDarkNightIconPatch = patch(
    name = "Dark night app icon",
    description = "In dark mode the launcher icon is the red play on a dark grey " +
        "gradient filling the whole icon, like the Phone icon; the white triangle " +
        "shows the gradient. Day icon untouched.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_YOUTUBE)
    execute {
        val icons = linkedSetOf<Pair<String, String>>()
        resourceXml("AndroidManifest.xml").use { manifest ->
            for (tag in listOf("application", "activity", "activity-alias")) {
                for (element in manifest.elements(tag)) {
                    for (attr in listOf("android:icon", "android:roundIcon")) {
                        val value = element.attribute(attr).orEmpty()
                        val match = Regex("@(mipmap|drawable)/(.+)").matchEntire(value)
                        if (match != null) icons.add(match.groupValues[1] to match.groupValues[2])
                    }
                }
            }
        }
        // Known YouTube launcher aliases also get the night variant.
        for (n in listOf("ic_launcher", "ringo2_ic_launcher")) icons.add("mipmap" to n)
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
            resourceFile("res/drawable-night/bos_yt_icon_background_night.xml").apply { parentFile.mkdirs(); writeText(gradientXml) }
            var done = 0
            for ((type, name) in icons) {
                val adaptivePaths = listDecodableFiles("res/$type*/$name.xml")
                    .filter { !it.contains("-night") }
                var text: String? = null
                for (path in adaptivePaths) {
                    try {
                        val t = resourceFile(path).readText()
                        if (t.contains("<adaptive-icon")) { text = t; break }
                    } catch (ignored: Exception) { }
                }
                val sourceText = text ?: continue
                fun layer(tag: String): String? =
                    Regex("<$tag\\b[^>]*(?:/>|>.*?</$tag>)", RegexOption.DOT_MATCHES_ALL)
                        .find(sourceText)?.value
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
                        val fgName = fgRef.groupValues[2]
                        var best: BufferedImage? = null
                        for (pattern in listOf(
                            "res/mipmap*/$fgName.png", "res/drawable*/$fgName.png",
                            "res/mipmap*/$fgName.webp", "res/drawable*/$fgName.webp",
                        )) {
                            for (path in listDecodableFiles(pattern)) {
                                if (path.contains("-night")) continue
                                try {
                                    val img = ImageIO.read(resourceFile(path, false))
                                    if (img != null && (best == null || img.width > best.width)) best = img
                                } catch (ignored: Exception) { }
                            }
                        }
                        if (best != null) {
                            for ((density, size) in densities) {
                                val play = bosNightPlay(best, size, insetX, insetY)
                                resourceFile("res/drawable-night-$density/bos_yt_play_night.png")
                                    .apply { parentFile.mkdirs(); writeBytes(bosEncode(play)) }
                                resourceFile("res/$type-night-$density/$name.png")
                                    .apply {
                                        parentFile.mkdirs()
                                        writeBytes(bosEncode(bosNightLegacy(play, size)))
                                    }
                            }
                            foreground =
                                "<foreground android:drawable=\"@drawable/bos_yt_play_night\" />"
                        }
                    }
                } catch (ignored: Exception) {
                    // Cosmetic: fall back to copied foreground on gradient.
                }
                val nightIcon =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                        "<adaptive-icon xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                        "    <background android:drawable=\"@drawable/bos_yt_icon_background_night\" />\n" +
                        "    " + foreground + "\n" +
                        "</adaptive-icon>\n"
                val nightDirs = linkedSetOf(
                    if (type == "mipmap") "mipmap-night-anydpi" else "drawable-night-anydpi",
                )
                for (path in adaptivePaths) {
                    val dir = path.removePrefix("res/").substringBefore("/")
                    if (dir.contains("anydpi")) {
                        nightDirs.add(type + "-night-" + dir.removePrefix("$type-"))
                    }
                }
                for (dir in nightDirs) {
                    resourceFile("res/$dir/$name.xml")
                        .apply { parentFile.mkdirs(); writeText(nightIcon) }
                }
                val bgRef = Regex(
                    "<background\\b[^>]*android:drawable=\"@(mipmap|drawable)/([^\"]+)\"",
                ).find(sourceText)
                if (bgRef != null) {
                    resourceFile("res/${bgRef.groupValues[1]}-night/${bgRef.groupValues[2]}.xml")
                        .apply { parentFile.mkdirs(); writeText(gradientXml) }
                }
                done++
            }
            if (done == 0) {
                resourceFile("res/drawable-night/bos_yt_icon_background_night.xml").delete()
            }
        }
    }
}
