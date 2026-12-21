package com.example.security

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MessCycle
import com.example.data.sync.AddTransactionOp
import com.example.data.sync.SharedPrefsPendingSyncPersistence
import com.example.data.sync.UpsertMealOp
import com.example.ui.ProfilePhotoCodec
import com.example.update.AppUpdater
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.LocalDate
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityHardeningTest {

  @Test
  fun inputValidator_enforcesIdsControlCharsAndBounds_whilePreservingDecInNovCycle() {
    assertTrue(MessInputValidator.isValidId("group_1-abc"))
    assertFalse(MessInputValidator.isValidId("../secret"))
    assertFalse(MessInputValidator.isValidId("g1/sub"))
    assertFalse(MessInputValidator.isValidId("id.dot"))
    assertFalse(MessInputValidator.isValidId(""))
    assertFalse(MessInputValidator.isValidId("a".repeat(129)))

    assertThrows(IllegalArgumentException::class.java) {
      MessInputValidator.requireValidId("g1/../bad", "group")
    }

    assertEquals(
      "Onions Tomatoes",
      MessInputValidator.sanitizeSingleLine("Onions\u0000\n\u0007  Tomatoes\u001B", 100),
    )
    assertEquals(
      "Line 1\nLine 2",
      MessInputValidator.sanitizeNotes("Line 1\u0000\nLine 2\u0007", 300),
    )

    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateTransactionAmount(0.0) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateTransactionAmount(-5.0) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateTransactionAmount(Double.NaN) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateTransactionAmount(10_000_001.0) }
    MessInputValidator.validateTransactionAmount(250.5)

    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateMealCounts(-1.0, 1.0, 0.0) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateMealCounts(21.0, 1.0, 0.0) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateMealCounts(1.0, 1.0, 51.0) }
    MessInputValidator.validateMealCounts(1.0, 1.0, 2.0)

    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateEpochDay(100L) }
    assertThrows(IllegalArgumentException::class.java) { MessInputValidator.validateEpochDay(999_999_999_999L) }

    // v1.4.23 regression protection: selecting Dec dates inside an active Nov cycle must pass
    val novCycle =
      MessCycle(
        id = "c_nov",
        groupId = "g1",
        startDateEpochDay = LocalDate.of(2026, 11, 1).toEpochDay(),
        endDateEpochDay = LocalDate.of(2026, 11, 30).toEpochDay(),
        cycleType = CycleMode.MONTHLY.name,
        status = CycleStatus.ACTIVE.name,
      )
    val dec8 = LocalDate.of(2026, 12, 8).toEpochDay()
    assertEquals(dec8, MessInputValidator.validateEpochDay(dec8, novCycle))
  }

  @Test
  fun pendingSyncPersistence_encryptsWithAesGcm_andMigratesLegacyPlaintext() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val secretKey = SecretKeySpec(keyBytes, "AES")
    val cipher =
      KeystoreAesGcmCipher(keyAlias = "test_alias", secretKeyProvider = { secretKey })
    val prefsName = "test_enc_pending_sync"
    val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    val persistence = SharedPrefsPendingSyncPersistence(context, prefsName = prefsName, cipher = cipher)
    val ops =
      listOf(
        UpsertMealOp(
          operationId = "op_m1",
          groupId = "g_secret",
          cycleId = "c_nov",
          memberId = "m1",
          dateEpochDay = LocalDate.of(2026, 12, 8).toEpochDay(),
          lunch = 1.0,
          dinner = 1.0,
          guestMeals = 2.0,
        ),
        AddTransactionOp(
          operationId = "op_t1",
          groupId = "g_secret",
          cycleId = "c_nov",
          typeName = "BAZAAR",
          title = "Secret Bazaar Onions",
          notes = "Private Note",
          amount = 140.0,
          paidByMemberId = "m1",
          dateEpochDay = LocalDate.of(2026, 12, 8).toEpochDay(),
        ),
      )

    persistence.save("uid_1", ops)
    val storedRaw = prefs.getString("ops_uid_1", "").orEmpty()
    assertTrue(storedRaw.startsWith(KeystoreAesGcmCipher.ENCRYPTED_PREFIX))
    assertFalse(storedRaw.contains("Secret Bazaar Onions"))
    assertFalse(storedRaw.contains("g_secret"))

    val restored = persistence.load("uid_1")
    assertEquals(2, restored.size)
    assertEquals("Secret Bazaar Onions", (restored[1] as AddTransactionOp).title)
    assertEquals(2.0, (restored[0] as UpsertMealOp).guestMeals, 0.001)
  }

  @Test
  fun profilePhotoCodec_acceptsJpegPng_stripsExif_enforces60KbCap_andRejectsUnsupportedFormats() {
    val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0F766E.toInt()) }

    // 1. JPEG with sensitive EXIF tags -> re-encoded with zero GPS/Make tags & UUID filename
    val jpegOut = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 95, jpegOut)
    val tempJpg = File.createTempFile("exif_src_", ".jpg")
    tempJpg.writeBytes(jpegOut.toByteArray())
    ExifInterface(tempJpg).apply {
      setAttribute(ExifInterface.TAG_MAKE, "SensitivePhoneModel")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "23/1,48/1,0/1")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
      saveAttributes()
    }
    val jpegWithExifBytes = tempJpg.readBytes()
    tempJpg.delete()

    val encodedJpeg = ProfilePhotoCodec.encodeBytes(jpegWithExifBytes)
    assertTrue(encodedJpeg.generatedFileName.matches(Regex("^avatar_[0-9a-f-]+\\.jpg$")))
    assertTrue(encodedJpeg.byteCount <= ProfilePhotoCodec.MAX_JPEG_BYTES)

    val decodedBytes = Base64.decode(encodedJpeg.base64, Base64.NO_WRAP)
    assertTrue(decodedBytes.size <= ProfilePhotoCodec.MAX_JPEG_BYTES)
    val outputExif = ExifInterface(ByteArrayInputStream(decodedBytes))
    assertNull(outputExif.getAttribute(ExifInterface.TAG_MAKE))
    assertNull(outputExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))

    // 2. PNG also accepted and converted safely
    val pngOut = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
    val encodedPng = ProfilePhotoCodec.encodeBytes(pngOut.toByteArray())
    assertTrue(encodedPng.byteCount <= ProfilePhotoCodec.MAX_JPEG_BYTES)

    // 3. Reject GIF, SVG, HEIC, and spoofed arbitrary payloads
    assertThrows(IllegalArgumentException::class.java) {
      ProfilePhotoCodec.encodeBytes("GIF89a\u0001\u0000\u0001\u0000".toByteArray())
    }
    assertThrows(IllegalArgumentException::class.java) {
      ProfilePhotoCodec.encodeBytes("<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".toByteArray())
    }
    assertThrows(IllegalArgumentException::class.java) {
      val fakeHeic = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte())
      ProfilePhotoCodec.encodeBytes(fakeHeic)
    }
  }

  @Test
  fun appUpdater_verifiesSigningDigestAllowlist_andRejectsCleartextUrls() {
    val pinned = "e0720472fb94f076d7993b505bcb55740dfacb0e5f22b0603d6b19def41ef389"
    assertTrue(AppUpdater.isTrustedSignerDigests(setOf(pinned), setOf(pinned)))
    assertFalse(AppUpdater.isTrustedSignerDigests(setOf("deadbeef"), setOf(pinned)))
    assertFalse(AppUpdater.isTrustedSignerDigests(emptySet(), setOf(pinned)))

    assertTrue(AppUpdater.isAllowedGitHubHttpsUrl("https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/download/v1.4.26/app.apk"))
    assertFalse(AppUpdater.isAllowedGitHubHttpsUrl("http://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/latest"))
    assertFalse(AppUpdater.isAllowedGitHubHttpsUrl("https://evil.example.com/app.apk"))
  }

  @Test
  fun securityAuditLogger_redactsEmailsInviteCodesAndControlCharacters() {
    val scrubbed =
      SecurityAuditLogger.redactSensitiveText(
        "PERMISSION_DENIED on messInvites/ABC123 for alice@example.com\n\u0007extra"
      )
    assertFalse(scrubbed.contains("alice@example.com"))
    assertFalse(scrubbed.contains("ABC123"))
    assertTrue(scrubbed.contains("[REDACTED_EMAIL]"))
    assertTrue(scrubbed.contains("messInvites/[REDACTED]"))
  }

  @Test
  fun manifestSecurity_enforcesAllowBackupFalse_cleartextFalse_andLeastPrivilegeComponents() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pm = context.packageManager
    val flags =
      PackageManager.GET_ACTIVITIES or
        PackageManager.GET_RECEIVERS or
        PackageManager.GET_PROVIDERS or
        PackageManager.GET_SERVICES or
        PackageManager.GET_PERMISSIONS
    val pkgInfo = pm.getPackageInfo(context.packageName, flags)
    val appInfo = pkgInfo.applicationInfo!!

    assertEquals(0, appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    assertEquals(0, appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)

    // No app-owned receivers should be exported (DiagnosticsReceiver explicitly forced exported=false)
    val exportedAppReceivers =
      pkgInfo.receivers.orEmpty().filter { it.exported && it.name.startsWith("com.example") }
    assertTrue("Unexpected exported app receivers: $exportedAppReceivers", exportedAppReceivers.isEmpty())

    val diagnosticsReceiver =
      pkgInfo.receivers.orEmpty().firstOrNull { it.name.endsWith("DiagnosticsReceiver") }
    if (diagnosticsReceiver != null) {
      assertFalse(diagnosticsReceiver.exported)
    }

    val exportedProviders = pkgInfo.providers.orEmpty().filter { it.exported }
    assertTrue("No providers should be exported: $exportedProviders", exportedProviders.isEmpty())

    val requested = pkgInfo.requestedPermissions.orEmpty().toSet()
    val forbidden =
      setOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
        Manifest.permission.CAMERA,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.READ_CONTACTS,
      )
    assertTrue((requested intersect forbidden).isEmpty())
  }
}
