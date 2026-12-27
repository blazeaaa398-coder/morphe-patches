package app.morphe.patches.youtube.layout.darkicon

import app.morphe.patcher.patch.listDecodableFiles
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE

/** Brave/Phone night gradient stops, by canvas height fraction. */
private fun bosGradientColor(frac: Double): Int {
    val f = frac.coerceIn(0.0, 1.0)
    fun lerp(a: Int, b: Int, t: Double) = (a + (b - a) * t).toInt()
    val v = if (f < 0.5) lerp(0x38, 0x26, f * 2) else lerp(0x26, 0x14, (f - 0.5) * 2)
    return (0xff shl 24) or (v shl 16) or (v shl 8) or v
}

private fun bosSample(src: BosPng, x: Double, y: Double): DoubleArray {
    val x0 = kotlin.math.floor(x).toInt().coerceIn(0, src.width - 1)
    val y0 = kotlin.math.floor(y).toInt().coerceIn(0, src.height - 1)
    val x1 = minOf(x0 + 1, src.width - 1)
    val y1 = minOf(y0 + 1, src.height - 1)
    val tx = (x - x0).coerceIn(0.0, 1.0)
    val ty = (y - y0).coerceIn(0.0, 1.0)
    val out = DoubleArray(4)
    val pts = arrayOf(
        Triple(x0, y0, (1 - tx) * (1 - ty)), Triple(x1, y0, tx * (1 - ty)),
        Triple(x0, y1, (1 - tx) * ty), Triple(x1, y1, tx * ty),
    )
    for ((px, py, wgt) in pts) {
        val c = src.argb[py * src.width + px]
        val a = (c ushr 24) / 255.0
        out[0] += a * wgt
        out[1] += ((c shr 16) and 0xff) * a * wgt
        out[2] += ((c shr 8) and 0xff) * a * wgt
        out[3] += (c and 0xff) * a * wgt
    }
    return out
}

private fun bosResize(src: BosPng, w: Int, h: Int): BosPng {
    val out = IntArray(w * h)
    val kx = maxOf(1, minOf(4, src.width / maxOf(1, w)))
    val ky = maxOf(1, minOf(4, src.height / maxOf(1, h)))
    for (y in 0 until h) for (x in 0 until w) {
        val acc = DoubleArray(4)
        for (sy in 0 until ky) for (sx in 0 until kx) {
            val px = (x + (sx + 0.5) / kx) * src.width / w - 0.5
            val py = (y + (sy + 0.5) / ky) * src.height / h - 0.5
            val smp = bosSample(src, px, py)
            for (i in 0..3) acc[i] += smp[i] / (kx * ky)
        }
        val a = acc[0].coerceIn(0.0, 1.0)
        fun ch(i: Int) = if (a <= 0.001) 0 else (acc[i] / a).toInt().coerceIn(0, 255)
        out[y * w + x] = ((a * 255).toInt() shl 24) or (ch(1) shl 16) or (ch(2) shl 8) or ch(3)
    }
    return BosPng(w, h, out)
}

private fun bosWhiteWeight(c: Int): Double {
    val r = (c shr 16) and 0xff
    val g = (c shr 8) and 0xff
    val b = c and 0xff
    val lo = minOf(r, g, b)
    val sat = maxOf(r, g, b) - lo
    var wgt = ((lo - 130) / 60.0).coerceIn(0.0, 1.0) *
        (1 - (sat / 60.0).coerceIn(0.0, 1.0))
    wgt = wgt * wgt * (3 - 2 * wgt)
    return wgt
}

private fun bosNightPlay(src: BosPng, canvas: Int, insetX: Double, insetY: Double): BosPng {
    // HQ supersampling 4x, smooth edges like the Brave icon.
    val up = bosResize(src, src.width * 4, src.height * 4)
    val placedW = maxOf(1, (canvas * (1 - 2 * insetX)).toInt())
    val placedH = maxOf(1, (canvas * (1 - 2 * insetY)).toInt())
    val scaled = bosResize(up, placedW, placedH)
    val out = IntArray(canvas * canvas) { 0 }
    val ox = (canvas - placedW) / 2
    val oy = (canvas - placedH) / 2
    for (y in 0 until placedH) for (x in 0 until placedW) {
        out[(oy + y) * canvas + ox + x] = scaled.argb[y * placedW + x]
    }
    // Flood fill from the border through transparent / near-white pixels:
    // that is the outer baked white background -> transparent, so the
    // gradient background layer fills the whole mask (no square/frame).
    // Near-white pixels NOT reached are the play triangle inside the red
    // shape: bake the Brave gradient into them by canvas height, opaque,
    // exactly like the Brave lion gaps / Maps pin centre. Transparency
    // alone left the triangle white on the device (BOS 1.0.67 verdict).
    val outer = BooleanArray(canvas * canvas)
    val stack = ArrayDeque<Int>()
    fun passable(i: Int): Boolean {
        val c = out[i]
        return (c ushr 24) < 128 || bosWhiteWeight(c) > 0.5
    }
    for (x in 0 until canvas) {
        for (i in intArrayOf(x, (canvas - 1) * canvas + x)) {
            if (!outer[i] && passable(i)) { outer[i] = true; stack.addLast(i) }
        }
    }
    for (y in 0 until canvas) {
        for (i in intArrayOf(y * canvas, y * canvas + canvas - 1)) {
            if (!outer[i] && passable(i)) { outer[i] = true; stack.addLast(i) }
        }
    }
    while (stack.isNotEmpty()) {
        val i = stack.removeLast()
        val x = i % canvas
        val y = i / canvas
        val neighbours = intArrayOf(
            if (x > 0) i - 1 else -1, if (x < canvas - 1) i + 1 else -1,
            if (y > 0) i - canvas else -1, if (y < canvas - 1) i + canvas else -1,
        )
        for (n in neighbours) {
            if (n >= 0 && !outer[n] && passable(n)) {
                outer[n] = true
                stack.addLast(n)
            }
        }
    }
    for (y in 0 until canvas) for (x in 0 until canvas) {
        val i = y * canvas + x
        val c = out[i]
        val a = c ushr 24
        if (a == 0) continue
        val wgt = bosWhiteWeight(c)
        if (wgt <= 0.0) continue
        if (outer[i]) {
            val na = (a * (1 - wgt)).toInt().coerceIn(0, 255)
            out[i] = (na shl 24) or (c and 0xffffff)
        } else {
            val grad = bosGradientColor(y.toDouble() / canvas)
            fun mix(fg: Int, bgc: Int) =
                (fg * (1 - wgt) + bgc * wgt).toInt().coerceIn(0, 255)
            out[i] = (a shl 24) or
                (mix((c shr 16) and 0xff, (grad shr 16) and 0xff) shl 16) or
                (mix((c shr 8) and 0xff, (grad shr 8) and 0xff) shl 8) or
                mix(c and 0xff, grad and 0xff)
        }
    }
    return BosPng(canvas, canvas, out)
}

private fun bosNightLegacy(play: BosPng, canvas: Int): BosPng {
    val out = IntArray(canvas * canvas) {
        bosGradientColor((it / canvas).toDouble() / canvas)
    }
    for (y in 0 until minOf(canvas, play.height)) {
        for (x in 0 until minOf(canvas, play.width)) {
            val c = play.argb[y * play.width + x]
            val a = (c ushr 24) / 255.0
            if (a <= 0.001) continue
            val bg = out[y * canvas + x]
            fun mix(fg: Int, bgc: Int) =
                (fg * a + bgc * (1 - a)).toInt().coerceIn(0, 255)
            out[y * canvas + x] = (0xff shl 24) or
                (mix((c shr 16) and 0xff, (bg shr 16) and 0xff) shl 16) or
                (mix((c shr 8) and 0xff, (bg shr 8) and 0xff) shl 8) or
                mix(c and 0xff, bg and 0xff)
        }
    }
    return BosPng(canvas, canvas, out)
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
                        var best: BosPng? = null
                        for (pattern in listOf(
                            "res/mipmap*/$fgName.png", "res/drawable*/$fgName.png",
                        )) {
                            for (path in listDecodableFiles(pattern)) {
                                if (path.contains("-night")) continue
                                try {
                                    val img = BosPng.decode(resourceFile(path, false).readBytes())
                                    if (img != null && (best == null || img.width > best.width)) best = img
                                } catch (ignored: Exception) { }
                            }
                        }
                        if (best != null) {
                            for ((density, size) in densities) {
                                val play = bosNightPlay(best, size, insetX, insetY)
                                resourceFile("res/drawable-night-$density/bos_yt_play_night.png")
                                    .apply { parentFile.mkdirs(); writeBytes(play.encodeRgba()) }
                                resourceFile("res/$type-night-$density/$name.png")
                                    .apply {
                                        parentFile.mkdirs()
                                        writeBytes(bosNightLegacy(play, size).encodeRgba())
                                    }
                            }
                            foreground =
                                "<foreground android:drawable=\"@drawable/bos_yt_play_night\" />"
                        }
                    }
                } catch (ignored: Exception) {
                    // Cosmetic: fall back to copied foreground on gradient.
                }
                if (!foreground.contains("bos_yt_play_night")) {
                    // Vector foreground fallback: white triangle fills
                    // become the dark gradient mid tone instead of
                    // staying white on the dark background.
                    val fgRef2 = Regex(
                        "android:drawable=\"@(mipmap|drawable)/([^\"]+)\"",
                    ).find(foreground)
                    if (fgRef2 != null) {
                        try {
                            val paths = listDecodableFiles(
                                "res/${fgRef2.groupValues[1]}*/${fgRef2.groupValues[2]}.xml",
                            ).filter { !it.contains("-night") }
                            for (path in paths) {
                                val xml = resourceFile(path).readText()
                                if (!xml.contains("<vector")) continue
                                val recoloured = xml
                                    .replace("#ffffff", "#262626", ignoreCase = true)
                                    .replace("#fff\"", "#262626\"", ignoreCase = true)
                                    .replace("@android:color/white", "#262626")
                                if (recoloured != xml) {
                                    resourceFile(
                                        "res/${fgRef2.groupValues[1]}-night/${fgRef2.groupValues[2]}.xml",
                                    ).apply { parentFile.mkdirs(); writeText(recoloured) }
                                }
                                break
                            }
                        } catch (ignored: Exception) {
                        }
                    }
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
