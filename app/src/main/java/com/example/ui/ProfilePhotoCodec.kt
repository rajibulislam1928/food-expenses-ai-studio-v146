package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

internal data class EncodedProfilePhoto(
  val base64: String,
  val generatedFileName: String,
  val byteCount: Int,
)

/**
 * Validates, EXIF-strips, re-encodes, and assigns a generated filename to uploaded avatars.
 * Accepts only JPEG, PNG, and WebP images (validated by MIME type and file magic bytes),
 * and caps the freshly compressed JPEG payload at 60,000 raw bytes.
 */
internal object ProfilePhotoCodec {
  const val MAX_JPEG_BYTES = 60_000
  private const val MAX_INPUT_BYTES = 15 * 1024 * 1024
  private const val MAX_SOURCE_DIMENSION = 16_384
  private const val TARGET_SAMPLE_MIN_SIDE = 512
  private val ALLOWED_MIME_TYPES =
    setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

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

  internal fun detectImageFormat(bytes: ByteArray): String? {
    if (bytes.size >= 3 &&
      bytes[0] == 0xFF.toByte() &&
      bytes[1] == 0xD8.toByte() &&
      bytes[2] == 0xFF.toByte()
    ) {
      return "image/jpeg"
    }
    if (bytes.size >= 8 &&
      bytes[0] == 0x89.toByte() &&
      bytes[1] == 0x50.toByte() &&
      bytes[2] == 0x4E.toByte() &&
      bytes[3] == 0x47.toByte() &&
      bytes[4] == 0x0D.toByte() &&
      bytes[5] == 0x0A.toByte() &&
      bytes[6] == 0x1A.toByte() &&
      bytes[7] == 0x0A.toByte()
    ) {
      return "image/png"
    }
    if (bytes.size >= 12 &&
      bytes[0] == 'R'.code.toByte() &&
      bytes[1] == 'I'.code.toByte() &&
      bytes[2] == 'F'.code.toByte() &&
      bytes[3] == 'F'.code.toByte() &&
      bytes[8] == 'W'.code.toByte() &&
      bytes[9] == 'E'.code.toByte() &&
      bytes[10] == 'B'.code.toByte() &&
      bytes[11] == 'P'.code.toByte()
    ) {
      return "image/webp"
    }
    return null
  }

  private fun orientationTransform(rawBytes: ByteArray): Matrix? {
    val orientation =
      runCatching {
        ExifInterface(ByteArrayInputStream(rawBytes))
          .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
      }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix()
    when (orientation) {
      ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
      ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
      ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
      ExifInterface.ORIENTATION_TRANSPOSE -> {
        matrix.postRotate(90f)
        matrix.postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_TRANSVERSE -> {
        matrix.postRotate(270f)
        matrix.postScale(-1f, 1f)
      }
      else -> return null
    }
    return matrix
  }

  fun encode(context: Context, uri: Uri): String = encodeDetailed(context, uri).base64

  fun encodeDetailed(context: Context, uri: Uri): EncodedProfilePhoto {
    val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.US)?.trim()
    if (mimeType != null && mimeType !in ALLOWED_MIME_TYPES) {
      throw IllegalArgumentException("Choose a JPEG, PNG, or WebP photo.")
    }

    val rawBytes =
      context.contentResolver.openInputStream(uri)?.use { readBoundedBytes(it, MAX_INPUT_BYTES) }
        ?: throw IllegalArgumentException("Could not read that photo. Please choose another image.")

    return encodeBytes(rawBytes)
  }

  internal fun encodeBytes(rawBytes: ByteArray): EncodedProfilePhoto {
    detectImageFormat(rawBytes)
      ?: throw IllegalArgumentException("Unsupported image format. Choose a JPEG, PNG, or WebP photo.")

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      throw IllegalArgumentException("Selected file is not a valid image.")
    }
    val decodedMime = bounds.outMimeType?.lowercase(Locale.US)
    if (decodedMime != null && decodedMime !in ALLOWED_MIME_TYPES) {
      throw IllegalArgumentException("Unsupported image format. Choose a JPEG, PNG, or WebP photo.")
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
    val decoded =
      BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
        ?: throw IllegalArgumentException("Could not read that photo. Please choose another image.")

    val matrix = orientationTransform(rawBytes)
    val oriented =
      if (matrix != null) {
        val transformed =
          Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (transformed !== decoded) decoded.recycle()
        transformed
      } else {
        decoded
      }

    val side = minOf(oriented.width, oriented.height)
    val crop = Bitmap.createBitmap(oriented, (oriented.width - side) / 2, (oriented.height - side) / 2, side, side)
    oriented.recycle()

    var dimension = 256
    while (dimension >= 96) {
      val scaled = Bitmap.createScaledBitmap(crop, dimension, dimension, true)
      for (quality in listOf(82, 72, 62, 52)) {
        val output = ByteArrayOutputStream()
        // Bitmap.compress emits raw pixels with zero EXIF/GPS/XMP metadata segments.
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
        val bytes = output.toByteArray()
        if (bytes.size <= MAX_JPEG_BYTES) {
          scaled.recycle()
          crop.recycle()
          return EncodedProfilePhoto(
            base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            generatedFileName = "avatar_${UUID.randomUUID()}.jpg",
            byteCount = bytes.size,
          )
        }
      }
      if (scaled !== crop) scaled.recycle()
      dimension -= 32
    }
    crop.recycle()
    throw IllegalArgumentException("That photo could not be compressed small enough. Choose another image.")
  }
}
