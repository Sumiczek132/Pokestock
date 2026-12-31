package com.pokestock.data

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.Dimension
import kotlinx.coroutines.runInterruptible
import okio.ByteString.Companion.encodeUtf8
import org.aomedia.avif.android.AvifDecoder
import java.nio.ByteBuffer

/** Opens AVIF pictures (the Chinese and older Japanese cards) on every phone; Android only does it itself on newer ones. */
class AvifPictures(private val source: ImageSource, private val options: Options) : Decoder {
    override suspend fun decode(): DecodeResult = runInterruptible {
        val bytes = source.source().readByteArray()
        val buf = ByteBuffer.allocateDirect(bytes.size)
        buf.put(bytes); buf.rewind()
        val info = AvifDecoder.Info()
        check(AvifDecoder.getInfo(buf, bytes.size, info)) { "not a readable picture" }
        buf.rewind()
        var bmp = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
        check(AvifDecoder.decode(buf, bytes.size, bmp)) { "picture didn't open" }
        // Keep only as many pixels as will be shown, so binder pages stay light on memory.
        val w = (options.size.width as? Dimension.Pixels)?.px ?: 0
        val h = (options.size.height as? Dimension.Pixels)?.px ?: 0
        val f = maxOf(w.toFloat() / info.width, h.toFloat() / info.height)
        val sampled = f > 0f && f < 0.8f
        if (sampled) {
            val small = Bitmap.createScaledBitmap(bmp, maxOf(1, Math.round(info.width * f)), maxOf(1, Math.round(info.height * f)), true)
            if (small !== bmp) { bmp.recycle(); bmp = small }
        }
        DecodeResult(BitmapDrawable(options.context.resources, bmp), sampled)
    }

    class Factory : Decoder.Factory {
        private val marks = listOf("ftypavif".encodeUtf8(), "ftypavis".encodeUtf8())
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? =
            if (marks.any { result.source.source().rangeEquals(4, it) }) AvifPictures(result.source, options) else null
    }
}
