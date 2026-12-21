package com.example.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.auth.findActivity
import com.example.security.SecurityAuditLogger
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val GITHUB_REPO_OWNER = "rajibulislam1928"
const val GITHUB_REPO_NAME = "food-expenses-ai-studio-v146"
const val GITHUB_LATEST_RELEASE_API =
  "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/latest"
const val GITHUB_LATEST_RELEASE_PAGE =
  "https://github.com/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/latest"

private const val MAX_APK_SIZE_BYTES = 250L * 1024L * 1024L
private const val MAX_JSON_SIZE_BYTES = 1024 * 1024
private const val MAX_REDIRECTS = 5
private const val EXPECTED_RELEASE_CERT_SHA256 =
  "e0720472fb94f076d7993b505bcb55740dfacb0e5f22b0603d6b19def41ef389"
private val ALLOWED_RELEASE_HOSTS =
  setOf(
    "api.github.com",
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
  )

data class AppUpdateReleaseInfo(
  val tagName: String,
  val versionName: String,
  val htmlUrl: String,
  val releaseNotes: String,
  val apkAssetName: String?,
  val apkDownloadUrl: String?,
  val apkSizeBytes: Long,
  val publishedAt: String?,
)

sealed interface AppUpdateCheckResult {
  data class UpdateAvailable(val release: AppUpdateReleaseInfo) : AppUpdateCheckResult
  data class UpToDate(val currentVersion: String, val latestVersion: String?) : AppUpdateCheckResult
  data class Failed(val message: String) : AppUpdateCheckResult
}

sealed interface AppUpdateUiState {
  data object Idle : AppUpdateUiState
  data object Checking : AppUpdateUiState
  data class UpToDate(val currentVersion: String, val checkedAtMillis: Long) : AppUpdateUiState
  data class UpdateAvailable(val release: AppUpdateReleaseInfo) : AppUpdateUiState
  data class Downloading(val release: AppUpdateReleaseInfo, val progress: Float?) : AppUpdateUiState
  data class ReadyToInstall(val release: AppUpdateReleaseInfo, val apkPath: String) : AppUpdateUiState
  data class Error(val message: String) : AppUpdateUiState
}

sealed interface ApkInstallOutcome {
  data object PromptLaunched : ApkInstallOutcome
  data object NeedsUnknownSourcesPermission : ApkInstallOutcome
  data class Failed(val message: String) : ApkInstallOutcome
}

internal object AppVersionComparator {
  data class ParsedVersion(
    val numbers: List<Int>,
    val isPreRelease: Boolean,
  ) : Comparable<ParsedVersion> {
    override fun compareTo(other: ParsedVersion): Int {
      val maxLen = maxOf(numbers.size, other.numbers.size)
      for (i in 0 until maxLen) {
        val left = numbers.getOrElse(i) { 0 }
        val right = other.numbers.getOrElse(i) { 0 }
        if (left != right) return left.compareTo(right)
      }
      if (isPreRelease != other.isPreRelease) {
        return if (isPreRelease) -1 else 1
      }
      return 0
    }
  }

  fun normalizeTag(raw: String): String =
    raw.trim().removePrefix("v").removePrefix("V")

  fun parse(raw: String): ParsedVersion? {
    val clean = normalizeTag(raw)
    if (clean.isEmpty()) return null
    val coreAndMeta = clean.split('+', limit = 2)[0]
    val dashIndex = coreAndMeta.indexOf('-')
    val numericPart = if (dashIndex >= 0) coreAndMeta.substring(0, dashIndex) else coreAndMeta
    val hasPreRelease = dashIndex >= 0
    val segments = numericPart.split('.').filter { it.isNotEmpty() }
    if (segments.isEmpty()) return null
    val numbers =
      segments.map { part ->
        part.takeWhile { it.isDigit() }.toIntOrNull() ?: return null
      }
    return ParsedVersion(numbers = numbers, isPreRelease = hasPreRelease)
  }

  fun isNewerVersion(currentVersion: String, candidateVersion: String): Boolean {
    val current = parse(currentVersion) ?: return false
    val candidate = parse(candidateVersion) ?: return false
    return candidate > current
  }
}

internal fun isAllowedGitHubHttpsUrl(rawUrl: String): Boolean {
  val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
  val scheme = uri.scheme?.lowercase() ?: return false
  val host = uri.host?.lowercase() ?: return false
  return scheme == "https" && host in ALLOWED_RELEASE_HOSTS
}

internal fun parseGitHubReleaseJson(jsonText: String): AppUpdateReleaseInfo? {
  val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
  if (root.optBoolean("draft", false)) return null
  val tagName = root.optString("tag_name", "").trim()
  if (tagName.isEmpty()) return null
  val versionName = AppVersionComparator.normalizeTag(tagName)
  val rawHtmlUrl = root.optString("html_url", "").trim()
  val htmlUrl =
    if (isAllowedGitHubHttpsUrl(rawHtmlUrl)) rawHtmlUrl else GITHUB_LATEST_RELEASE_PAGE
  val releaseNotes = root.optString("body", "").trim().take(600)
  val publishedAt = root.optString("published_at", "").trim().takeIf { it.isNotEmpty() }

  val assets = root.optJSONArray("assets")
  var bestAssetName: String? = null
  var bestDownloadUrl: String? = null
  var bestSizeBytes = 0L
  if (assets != null) {
    for (i in 0 until assets.length()) {
      val item = assets.optJSONObject(i) ?: continue
      val name = item.optString("name", "").trim()
      val downloadUrl = item.optString("browser_download_url", "").trim()
      val size = item.optLong("size", 0L)
      if (!name.endsWith(".apk", ignoreCase = true)) continue
      if (name.contains("androidTest", ignoreCase = true)) continue
      if (size <= 0L || size > MAX_APK_SIZE_BYTES) continue
      if (!isAllowedGitHubHttpsUrl(downloadUrl)) continue
      val isPreferred =
        bestDownloadUrl == null ||
          (!bestAssetName.orEmpty().contains("release", ignoreCase = true) &&
            name.contains("release", ignoreCase = true))
      if (isPreferred) {
        bestAssetName = name
        bestDownloadUrl = downloadUrl
        bestSizeBytes = size
      }
    }
  }

  return AppUpdateReleaseInfo(
    tagName = tagName,
    versionName = versionName,
    htmlUrl = htmlUrl,
    releaseNotes = releaseNotes,
    apkAssetName = bestAssetName,
    apkDownloadUrl = bestDownloadUrl,
    apkSizeBytes = bestSizeBytes,
    publishedAt = publishedAt,
  )
}

internal fun sanitizeApkFileName(rawName: String?, fallbackTag: String): String {
  val candidate =
    (rawName ?: "app-update-$fallbackTag.apk")
      .trim()
      .replace(Regex("[^A-Za-z0-9._-]"), "_")
  return if (candidate.endsWith(".apk", ignoreCase = true)) candidate else "$candidate.apk"
}

private fun openAllowlistedHttpsConnection(
  initialUrl: String,
  acceptHeader: String,
): HttpURLConnection {
  var currentUrl = initialUrl
  repeat(MAX_REDIRECTS + 1) {
    require(isAllowedGitHubHttpsUrl(currentUrl)) {
      "Blocked untrusted update host."
    }
    val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
      instanceFollowRedirects = false
      connectTimeout = 15_000
      readTimeout = 30_000
      requestMethod = "GET"
      setRequestProperty("Accept", acceptHeader)
      setRequestProperty("User-Agent", "$GITHUB_REPO_NAME-AndroidUpdater")
    }
    val status = connection.responseCode
    if (status in 300..399) {
      val location = connection.getHeaderField("Location")?.trim().orEmpty()
      connection.disconnect()
      require(location.isNotEmpty()) { "Update server returned an empty redirect." }
      val resolved = URI(currentUrl).resolve(location).toString()
      currentUrl = resolved
    } else {
      return connection
    }
  }
  error("Too many redirects while contacting GitHub Releases.")
}

object AppUpdater {
  suspend fun checkForLatestRelease(
    currentVersion: String,
    apiUrl: String = GITHUB_LATEST_RELEASE_API,
  ): AppUpdateCheckResult =
    withContext(Dispatchers.IO) {
      var connection: HttpURLConnection? = null
      try {
        connection =
          openAllowlistedHttpsConnection(
            initialUrl = apiUrl,
            acceptHeader = "application/vnd.github+json",
          )
        val status = connection.responseCode
        when (status) {
          HttpURLConnection.HTTP_OK -> {
            val bytes =
              connection.inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                  val read = stream.read(buf)
                  if (read < 0) break
                  total += read
                  require(total <= MAX_JSON_SIZE_BYTES) { "Release metadata response too large." }
                  out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
              }
            val release =
              parseGitHubReleaseJson(bytes)
                ?: return@withContext AppUpdateCheckResult.UpToDate(currentVersion, null)
            if (AppVersionComparator.isNewerVersion(currentVersion, release.versionName)) {
              AppUpdateCheckResult.UpdateAvailable(release)
            } else {
              AppUpdateCheckResult.UpToDate(currentVersion, release.versionName)
            }
          }
          HttpURLConnection.HTTP_NOT_FOUND -> {
            AppUpdateCheckResult.UpToDate(currentVersion, null)
          }
          403, 429 -> {
            AppUpdateCheckResult.Failed("GitHub update check rate-limited. Try again in a few minutes.")
          }
          else -> {
            AppUpdateCheckResult.Failed("Could not check updates (HTTP $status).")
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        AppUpdateCheckResult.Failed("Unable to check for updates. Verify your internet connection.")
      } finally {
        connection?.disconnect()
      }
    }

  suspend fun downloadReleaseApk(
    context: Context,
    release: AppUpdateReleaseInfo,
    onProgress: (Float?) -> Unit,
  ): Result<File> =
    withContext(Dispatchers.IO) {
      runCatching {
        val downloadUrl =
          release.apkDownloadUrl?.takeIf { isAllowedGitHubHttpsUrl(it) }
            ?: error("This release does not have a direct APK asset. Open the release page instead.")
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

        val targetName = sanitizeApkFileName(release.apkAssetName, release.tagName)
        val partFile = File(updatesDir, "$targetName.part")
        val finalFile = File(updatesDir, targetName)

        var connection: HttpURLConnection? = null
        try {
          connection =
            openAllowlistedHttpsConnection(
              initialUrl = downloadUrl,
              acceptHeader = "application/octet-stream",
            )
          val status = connection.responseCode
          require(status == HttpURLConnection.HTTP_OK) {
            "Download failed (HTTP $status)."
          }
          val expectedLength =
            connection.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
          if (expectedLength > MAX_APK_SIZE_BYTES) {
            error("Update APK exceeds the maximum allowed size.")
          }

          onProgress(0f)
          var downloaded = 0L
          val header = ByteArray(4)
          var headerBytesRead = 0

          connection.inputStream.use { input ->
            FileOutputStream(partFile).use { output ->
              val buffer = ByteArray(16 * 1024)
              while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (headerBytesRead < 4) {
                  val needed = minOf(4 - headerBytesRead, count)
                  System.arraycopy(buffer, 0, header, headerBytesRead, needed)
                  headerBytesRead += needed
                  if (headerBytesRead == 4 &&
                    !(header[0] == 0x50.toByte() &&
                      header[1] == 0x4B.toByte() &&
                      header[2] == 0x03.toByte() &&
                      header[3] == 0x04.toByte())
                  ) {
                    error("Downloaded file is not a valid APK package.")
                  }
                }
                downloaded += count
                if (downloaded > MAX_APK_SIZE_BYTES) {
                  error("Downloaded APK exceeds the maximum allowed size.")
                }
                output.write(buffer, 0, count)
                if (expectedLength > 0L) {
                  onProgress((downloaded.toFloat() / expectedLength.toFloat()).coerceIn(0f, 1f))
                } else {
                  onProgress(null)
                }
              }
              output.fd.sync()
            }
          }

          require(headerBytesRead == 4) { "Downloaded APK file is empty." }
          if (finalFile.exists()) finalFile.delete()
          check(partFile.renameTo(finalFile)) { "Could not prepare APK file for installation." }
          finalFile
        } finally {
          connection?.disconnect()
          if (partFile.exists()) {
            runCatching { partFile.delete() }
          }
        }
      }
    }

  internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  internal fun isTrustedSignerDigests(
    candidateDigests: Set<String>,
    installedDigests: Set<String>,
  ): Boolean {
    if (candidateDigests.isEmpty()) return false
    val allowed =
      if (installedDigests.isNotEmpty()) installedDigests + EXPECTED_RELEASE_CERT_SHA256
      else setOf(EXPECTED_RELEASE_CERT_SHA256)
    return candidateDigests.any { it.lowercase() in allowed }
  }

  @Suppress("DEPRECATION")
  internal fun verifyApkPackageAndSignature(context: Context, apkFile: File): String? {
    val pm = context.packageManager
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
      } else {
        PackageManager.GET_SIGNATURES
      }
    val archiveInfo =
      pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        ?: return "Downloaded update APK could not be parsed."
    if (archiveInfo.packageName != context.packageName) {
      SecurityAuditLogger.logEvent("UPDATE_PACKAGE_MISMATCH", archiveInfo.packageName ?: "unknown")
      return "Update package ID does not match this app."
    }

    val archiveSigners =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        archiveInfo.signingInfo?.apkContentsSigners
      } else {
        archiveInfo.signatures
      }
    val candidateDigests = archiveSigners.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()

    val installedInfo = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
    val installedSigners =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        installedInfo?.signingInfo?.apkContentsSigners
      } else {
        installedInfo?.signatures
      }
    val installedDigests = installedSigners.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()

    if (!isTrustedSignerDigests(candidateDigests, installedDigests)) {
      SecurityAuditLogger.logEvent("UPDATE_SIGNATURE_MISMATCH")
      return "Update APK signature verification failed. Refusing installation."
    }
    return null
  }

  fun installDownloadedApk(context: Context, apkFile: File): ApkInstallOutcome {
    if (!apkFile.exists()) {
      return ApkInstallOutcome.Failed("Update APK is missing. Download it again.")
    }
    verifyApkPackageAndSignature(context, apkFile)?.let { err ->
      runCatching { apkFile.delete() }
      return ApkInstallOutcome.Failed(err)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      return ApkInstallOutcome.NeedsUnknownSourcesPermission
    }
    return runCatching {
      val contentUri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
      val host = context.findActivity() ?: context
      val installIntent =
        Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(contentUri, "application/vnd.android.package-archive")
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          if (host !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        }
      host.startActivity(installIntent)
      ApkInstallOutcome.PromptLaunched
    }.getOrElse {
      ApkInstallOutcome.Failed("Could not open Android package installer.")
    }
  }

  fun openUnknownSourcesSettings(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    return runCatching {
      val host = context.findActivity() ?: context
      val intent =
        Intent(
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
          Uri.parse("package:${context.packageName}"),
        ).apply {
          if (host !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        }
      host.startActivity(intent)
      true
    }.getOrDefault(false)
  }

  fun openReleasePage(context: Context, url: String = GITHUB_LATEST_RELEASE_PAGE): Boolean {
    val safeUrl = if (isAllowedGitHubHttpsUrl(url)) url else GITHUB_LATEST_RELEASE_PAGE
    return runCatching {
      val host = context.findActivity() ?: context
      val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
          if (host !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        }
      host.startActivity(intent)
      true
    }.getOrDefault(false)
  }
}
