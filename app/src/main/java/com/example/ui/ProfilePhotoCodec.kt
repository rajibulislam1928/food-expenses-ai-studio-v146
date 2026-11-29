package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

/** Encodes a small, square avatar for the group's member document. */
internal object ProfilePhotoCodec {
  private const val MAX_JPEG_BYTES = 60_000
  private const val MAX_INPUT_BYTES = 15 * 1024 * 1024
  private const val MAX_SOURCE_DIMENSION = 16_384
  private const val TARGET_SAMPLE_MIN_SIDE = 512
  private val ALLOWED_MIME_TYPES =
    setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif")

  private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
      val read = stream.read(buffer)
      if (read < 0) break
      total += read
      if (total > maxBytes) {
        throw IllegalArgumentException("That photo is too large. Choose an image under 15 MB.")
      }
      out.write(buffer, 0, read)
    }
    return out.toByteArray()
  }

  fun encode(context: Context, uri: Uri): String {
    val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.US)
    if (mimeType != null && mimeType !in ALLOWED_MIME_TYPES) {
      throw IllegalArgumentException("Choose a JPEG, PNG, or WebP photo.")
    }

    val rawBytes =
      context.contentResolver.openInputStream(uri)?.use { readBoundedBytes(it, MAX_INPUT_BYTES) }
        ?: throw IllegalArgumentException("Could not read that photo. Please choose another image.")

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      throw IllegalArgumentException("Selected file is not a valid image.")
    }
    if (bounds.outWidth > MAX_SOURCE_DIMENSION || bounds.outHeight > MAX_SOURCE_DIMENSION) {
      throw IllegalArgumentException("Image dimensions are too large. Choose a smaller photo.")
    }

    var sampleSize = 1
    while (
      (bounds.outWidth / (sampleSize * 2)) >= TARGET_SAMPLE_MIN_SIDE &&
        (bounds.outHeight / (sampleSize * 2)) >= TARGET_SAMPLE_MIN_SIDE
    ) {
      sampleSize *= 2
    }

    val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val source =
      BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
        ?: throw IllegalArgumentException("Could not read that photo. Please choose another image.")
    val side = minOf(source.width, source.height)
    val crop = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    source.recycle()

    var dimension = 256
    while (dimension >= 96) {
      val scaled = Bitmap.createScaledBitmap(crop, dimension, dimension, true)
      for (quality in listOf(82, 72, 62, 52)) {
        val output = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
        val bytes = output.toByteArray()
        if (bytes.size <= MAX_JPEG_BYTES) {
          scaled.recycle()
          crop.recycle()
          return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
      }
      if (scaled !== crop) scaled.recycle()
      dimension -= 32
    }
    crop.recycle()
    throw IllegalArgumentException("That photo could not be compressed small enough. Choose another image.")
  }
}
