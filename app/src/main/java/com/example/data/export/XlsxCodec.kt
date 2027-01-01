package com.example.data.export

import android.util.Xml
import com.example.data.model.MealEntry
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.data.model.TransactionType
import com.example.domain.CycleSummary
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.xmlpull.v1.XmlPullParser

data class ImportedMemberRow(
  val memberId: String = "",
  val name: String,
  val role: String = "MEMBER",
  val isActive: Boolean = true,
  val linkedUid: String = "",
)

data class ImportedMealRow(
  val memberName: String,
  val dateEpochDay: Long,
  val lunch: Double,
  val dinner: Double,
  val guestMeals: Double,
  val memberId: String = "",
)

data class ImportedTransactionRow(
  val type: String,
  val title: String,
  val notes: String,
  val amount: Double,
  val payerName: String,
  val dateEpochDay: Long,
  val paidByMemberId: String = "",
)

data class ImportedWorkbookData(
  val memberNames: List<String>,
  val meals: List<ImportedMealRow>,
  val transactions: List<ImportedTransactionRow>,
  val members: List<ImportedMemberRow> = emptyList(),
)

/**
 * Self-contained OpenXML (.xlsx) workbook reader and writer using standard Android Zip and
 * XmlPullParser APIs so multi-sheet Excel exports work offline with zero dependency bloat.
 */
object XlsxCodec {

  private const val MAX_COMPRESSED_XLSX_BYTES = 5 * 1024 * 1024
  private const val MAX_ZIP_ENTRIES = 64
  private const val MAX_ENTRY_UNCOMPRESSED_BYTES = 2 * 1024 * 1024
  private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 10 * 1024 * 1024
  private const val MAX_SHEET_ROWS = 10_000

  private data class SheetData(val name: String, val rows: List<List<Any>>)

  fun writeWorkbook(
    outputStream: OutputStream,
    group: MessGroup,
    cycle: MessCycle,
    summary: CycleSummary,
    members: List<MessMember>,
    mealEntries: List<MealEntry>,
    transactions: List<MessTransaction>,
    periodTitle: String = cycle.label,
    periodType: String = cycle.cycleType,
    periodStatus: String = cycle.status,
  ) {
    val memberById = members.associateBy { it.id }

    val summaryRows = buildList<List<Any>> {
      add(listOf("Mess Expense Report", group.name))
      add(listOf("Period", periodTitle, "Type", periodType, "Status", periodStatus))
      add(listOf("Currency", group.currencySymbol))
      add(emptyList())
      add(listOf("Metric", "Value"))
      add(listOf("Total Meals", summary.totalMeals))
      add(listOf("Total Bazaar", summary.totalBazaar))
      add(listOf("Total Fixed / Utilities", summary.totalFixed))
      add(listOf("Meal Rate", summary.mealRate))
      add(listOf("Total Deposits", summary.totalDeposits))
      add(listOf("Mess Pool Balance", summary.messPoolCashBalance))
      add(emptyList())
      add(
        listOf(
          "Member",
          "Active",
          "Meals",
          "Meal Cost",
          "Fixed Share",
          "Total Payable",
          "Deposited",
          "Out of Pocket",
          "Net Balance",
        )
      )
      summary.standings.forEach { st ->
        add(
          listOf(
            st.member.name,
            if (st.member.isActive) "Yes" else "No",
            st.totalMeals,
            st.mealCost,
            st.fixedShare,
            st.totalPayable,
            st.totalDeposited,
            st.outOfPocketPaid,
            st.netBalance,
          )
        )
      }
    }

    val settlementRows = buildList<List<Any>> {
      add(listOf("From", "To", "Amount", "Transfer Type", "Status"))
      if (summary.settlementTransfers.isEmpty()) {
        add(listOf("All Members", "Balanced", 0.0, "Settled", "No transfers needed"))
      } else {
        summary.settlementTransfers.forEach { tr ->
          add(
            listOf(
              tr.fromMemberName,
              tr.toRecipientName,
              tr.amount,
              tr.category,
              "Pending Settlement",
            )
          )
        }
      }
      add(emptyList())
      add(listOf("Member", "Total Payable", "Total Credits", "Net Balance", "Standing"))
      summary.standings.forEach { st ->
        val standingLabel =
          when {
            kotlin.math.abs(st.netBalance) < 0.01 -> "Settled"
            st.netBalance > 0.0 -> "Refundable"
            else -> "Due Payable"
          }
        add(listOf(st.member.name, st.totalPayable, st.totalCredits, st.netBalance, standingLabel))
      }
    }

    val memberRows = buildList<List<Any>> {
      add(listOf("Name", "Role", "Active", "Member ID", "Linked UID"))
      members.forEach { m ->
        add(listOf(m.name, m.role, if (m.isActive) "YES" else "NO", m.id, m.linkedUid))
      }
    }

    val mealRows = buildList<List<Any>> {
      add(listOf("Date", "Member", "Lunch", "Dinner", "Guest Meals", "Total Meals", "Member ID"))
      mealEntries
        .filterNot { entry -> entry.totalMeals() == 0.0 && memberById[entry.memberId] == null }
        .sortedWith(compareByDescending<MealEntry> { it.dateEpochDay }.thenBy { memberById[it.memberId]?.name ?: "" })
        .forEach { entry ->
          val memberName = memberById[entry.memberId]?.name ?: "Unknown"
          add(
            listOf(
              LocalDate.ofEpochDay(entry.dateEpochDay).toString(),
              memberName,
              entry.lunch,
              entry.dinner,
              entry.guestMeals,
              entry.totalMeals(),
              entry.memberId,
            )
          )
        }
    }

    val txRows = buildList<List<Any>> {
      add(listOf("Date", "Type", "Title", "Amount", "Paid By", "Notes", "Paid By Member ID"))
      transactions
        .sortedByDescending { it.dateEpochDay }
        .forEach { tx ->
          val payerName =
            if (tx.paidByMemberId == MessTransaction.POOL_PAYER_ID) {
              "Mess Pool"
            } else {
              memberById[tx.paidByMemberId]?.name ?: "Mess Pool"
            }
          add(
            listOf(
              LocalDate.ofEpochDay(tx.dateEpochDay).toString(),
              tx.type,
              tx.title,
              tx.amount,
              payerName,
              tx.notes,
              tx.paidByMemberId,
            )
          )
        }
    }

    val sheets =
      listOf(
        SheetData("Summary", summaryRows),
        SheetData("Settlements", settlementRows),
        SheetData("Members", memberRows),
        SheetData("Meals", mealRows),
        SheetData("Transactions", txRows),
      )

    ZipOutputStream(outputStream).use { zip ->
      writeZipEntry(zip, "[Content_Types].xml", contentTypesXml(sheets.size))
      writeZipEntry(zip, "_rels/.rels", rootRelsXml())
      writeZipEntry(zip, "xl/workbook.xml", workbookXml(sheets))
      writeZipEntry(zip, "xl/_rels/workbook.xml.rels", workbookRelsXml(sheets.size))
      writeZipEntry(zip, "xl/styles.xml", stylesXml())
      sheets.forEachIndexed { index, sheet ->
        writeZipEntry(zip, "xl/worksheets/sheet${index + 1}.xml", sheetXml(sheet.rows))
      }
    }
  }

  private fun readBoundedStream(stream: InputStream, maxBytes: Int, tooLargeMessage: String): ByteArray {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
      val read = stream.read(buffer)
      if (read < 0) break
      total += read
      if (total > maxBytes) throw IllegalArgumentException(tooLargeMessage)
      out.write(buffer, 0, read)
    }
    return out.toByteArray()
  }

  private fun hasZipMagicHeader(bytes: ByteArray): Boolean =
    bytes.size >= 4 &&
      bytes[0] == 0x50.toByte() &&
      bytes[1] == 0x4B.toByte() &&
      bytes[2] == 0x03.toByte() &&
      bytes[3] == 0x04.toByte()

  private fun newSafePullParser(): XmlPullParser =
    Xml.newPullParser().apply {
      runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
      runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#validation", false) }
    }

  fun readWorkbook(inputStream: InputStream): ImportedWorkbookData {
    val archiveBytes =
      readBoundedStream(
        inputStream,
        MAX_COMPRESSED_XLSX_BYTES,
        "Workbook file is too large (max 5 MB).",
      )
    if (!hasZipMagicHeader(archiveBytes)) {
      throw IllegalArgumentException("Please select a valid .xlsx Excel workbook.")
    }

    val entries = mutableMapOf<String, ByteArray>()
    var entryCount = 0
    var totalUncompressedBytes = 0
    ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        entryCount += 1
        if (entryCount > MAX_ZIP_ENTRIES) {
          throw IllegalArgumentException("Workbook contains too many archive entries.")
        }
        val cleanName = entry.name.replace('\\', '/').trimStart('/')
        if (cleanName.split('/').any { it == ".." }) {
          throw IllegalArgumentException("Workbook contains an invalid archive path.")
        }
        if (!entry.isDirectory) {
          val remainingBudget = MAX_TOTAL_UNCOMPRESSED_BYTES - totalUncompressedBytes
          val entryBudget = minOf(MAX_ENTRY_UNCOMPRESSED_BYTES, remainingBudget)
          val entryBytes =
            readBoundedStream(
              zip,
              entryBudget,
              "Workbook archive exceeds uncompressed safety limits.",
            )
          totalUncompressedBytes += entryBytes.size
          if (cleanName.endsWith(".xml", ignoreCase = true) ||
            cleanName.endsWith(".rels", ignoreCase = true)
          ) {
            entries[cleanName] = entryBytes
          }
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }

    if (!entries.containsKey("xl/workbook.xml") &&
      entries.keys.none { it.startsWith("xl/worksheets/") }
    ) {
      throw IllegalArgumentException("The selected file is not a valid .xlsx Excel workbook.")
    }

    val sharedStrings =
      entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()

    val sheetNamesByTarget = parseWorkbookTargets(entries["xl/workbook.xml"], entries["xl/_rels/workbook.xml.rels"])
    val parsedSheets = mutableMapOf<String, List<List<String>>>()
    sheetNamesByTarget.forEach { (sheetName, zipPath) ->
      val bytes = entries[zipPath] ?: entries["xl/$zipPath"]
      if (bytes != null) {
        parsedSheets[sheetName.lowercase()] = parseSheetRows(bytes, sharedStrings)
      }
    }

    fun headerCol(header: List<String>?, fallback: Int, vararg names: String): Int {
      if (header == null) return fallback
      val idx = header.indexOfFirst { cell ->
        val clean = cell.trim()
        names.any { alias -> clean.equals(alias, ignoreCase = true) }
      }
      return if (idx >= 0) idx else fallback
    }

    val importedMembersByKey = linkedMapOf<String, ImportedMemberRow>()
    val memberNames = linkedSetOf<String>()
    fun recordImportedMember(
      memberId: String,
      name: String,
      role: String = "MEMBER",
      isActive: Boolean = true,
      linkedUid: String = "",
    ) {
      val cleanId = memberId.trim()
      val cleanName = name.trim()
      val cleanUid = linkedUid.trim()
      if (cleanName.isNotBlank()) memberNames.add(cleanName)
      if (cleanId.isBlank() && cleanName.isBlank()) return
      val key =
        when {
          cleanId.isNotBlank() -> "id:$cleanId"
          cleanUid.isNotBlank() -> "uid:$cleanUid"
          else -> "name:${cleanName.lowercase()}"
        }
      if (!importedMembersByKey.containsKey(key)) {
        importedMembersByKey[key] =
          ImportedMemberRow(
            memberId = cleanId,
            name = cleanName.ifBlank { cleanId },
            role = role.ifBlank { "MEMBER" },
            isActive = isActive,
            linkedUid = cleanUid,
          )
      }
    }

    val memberSheetRows = parsedSheets["members"].orEmpty()
    val memberHeader = memberSheetRows.firstOrNull()
    val mNameCol = headerCol(memberHeader, 0, "Name")
    val mRoleCol = headerCol(memberHeader, 1, "Role")
    val mActiveCol = headerCol(memberHeader, 2, "Active")
    val mIdCol = headerCol(memberHeader, -1, "Member ID", "MemberId")
    val mUidCol = headerCol(memberHeader, -1, "Linked UID", "LinkedUid")
    memberSheetRows.drop(1).forEach { row ->
      val name = row.getOrNull(mNameCol)?.trim().orEmpty()
      val role = row.getOrNull(mRoleCol)?.trim().orEmpty().ifBlank { "MEMBER" }
      val activeRaw = row.getOrNull(mActiveCol)?.trim().orEmpty()
      val isActive = !activeRaw.equals("NO", ignoreCase = true) && !activeRaw.equals("FALSE", ignoreCase = true)
      val memberId = if (mIdCol >= 0) row.getOrNull(mIdCol)?.trim().orEmpty() else ""
      val linkedUid = if (mUidCol >= 0) row.getOrNull(mUidCol)?.trim().orEmpty() else ""
      recordImportedMember(memberId, name, role, isActive, linkedUid)
    }

    val meals = mutableListOf<ImportedMealRow>()
    val mealSheetRows = parsedSheets["meals"].orEmpty()
    val mealHeader = mealSheetRows.firstOrNull()
    val hasLegacyBreakfastCol =
      mealHeader?.any { it.equals("Breakfast", ignoreCase = true) } == true
    val mealDateCol = headerCol(mealHeader, 0, "Date")
    val mealMemberCol = headerCol(mealHeader, 1, "Member")
    val lunchCol = headerCol(mealHeader, if (hasLegacyBreakfastCol) 3 else 2, "Lunch")
    val dinnerCol = headerCol(mealHeader, if (hasLegacyBreakfastCol) 4 else 3, "Dinner")
    val guestCol = headerCol(mealHeader, if (hasLegacyBreakfastCol) 5 else 4, "Guest Meals", "Guest")
    val mealMemberIdCol = headerCol(mealHeader, -1, "Member ID", "MemberId")
    mealSheetRows.drop(1).forEach { row ->
      val dateStr = row.getOrNull(mealDateCol)?.trim().orEmpty()
      val memberName = row.getOrNull(mealMemberCol)?.trim().orEmpty()
      val memberId = if (mealMemberIdCol >= 0) row.getOrNull(mealMemberIdCol)?.trim().orEmpty() else ""
      if (dateStr.isNotBlank() && (memberId.isNotBlank() || memberName.isNotBlank())) {
        val epochDay = parseEpochDay(dateStr)
        val lunch = row.getOrNull(lunchCol)?.toDoubleOrNull() ?: 0.0
        val dinner = row.getOrNull(dinnerCol)?.toDoubleOrNull() ?: 0.0
        val guest = row.getOrNull(guestCol)?.toDoubleOrNull() ?: 0.0
        if (memberId.isBlank() || memberName != "Unknown") {
          recordImportedMember(memberId = memberId, name = memberName)
        }
        meals.add(
          ImportedMealRow(
            memberName = memberName,
            dateEpochDay = epochDay,
            lunch = lunch.coerceIn(0.0, 20.0),
            dinner = dinner.coerceIn(0.0, 20.0),
            guestMeals = guest.coerceIn(0.0, 50.0),
            memberId = memberId,
          )
        )
      }
    }

    val transactions = mutableListOf<ImportedTransactionRow>()
    val txSheetRows = parsedSheets["transactions"].orEmpty()
    val txHeader = txSheetRows.firstOrNull()
    val txDateCol = headerCol(txHeader, 0, "Date")
    val txTypeCol = headerCol(txHeader, 1, "Type")
    val txTitleCol = headerCol(txHeader, 2, "Title")
    val txAmountCol = headerCol(txHeader, 3, "Amount")
    val txPayerCol = headerCol(txHeader, 4, "Paid By")
    val txNotesCol = headerCol(txHeader, 5, "Notes")
    val txPayerIdCol = headerCol(txHeader, -1, "Paid By Member ID", "PaidByMemberId")
    txSheetRows.drop(1).forEach { row ->
      val dateStr = row.getOrNull(txDateCol)?.trim().orEmpty()
      val rawType = row.getOrNull(txTypeCol)?.trim()?.uppercase().orEmpty()
      val title = row.getOrNull(txTitleCol)?.trim().orEmpty()
      val amount = row.getOrNull(txAmountCol)?.toDoubleOrNull() ?: 0.0
      val payerName = row.getOrNull(txPayerCol)?.trim().orEmpty()
      val notes = row.getOrNull(txNotesCol)?.trim().orEmpty()
      val payerId = if (txPayerIdCol >= 0) row.getOrNull(txPayerIdCol)?.trim().orEmpty() else ""
      if (title.isNotBlank() && amount > 0.0) {
        val normalizedType =
          TransactionType.entries.firstOrNull { it.name == rawType }?.name
            ?: TransactionType.BAZAAR.name
        val isPool =
          payerId == MessTransaction.POOL_PAYER_ID ||
            (payerId.isBlank() && (payerName.isBlank() || payerName.equals("Mess Pool", ignoreCase = true)))
        if (!isPool) {
          recordImportedMember(memberId = payerId, name = payerName)
        }
        transactions.add(
          ImportedTransactionRow(
            type = normalizedType,
            title = title.take(100),
            notes = notes.take(300),
            amount = amount,
            payerName = payerName,
            dateEpochDay = parseEpochDay(dateStr),
            paidByMemberId = payerId,
          )
        )
      }
    }

    return ImportedWorkbookData(
      memberNames = memberNames.toList(),
      meals = meals,
      transactions = transactions,
      members = importedMembersByKey.values.toList(),
    )
  }

  private fun parseEpochDay(raw: String): Long {
    return runCatching { LocalDate.parse(raw).toEpochDay() }
      .getOrElse {
        val excelSerial = raw.toDoubleOrNull()
        if (excelSerial != null && excelSerial > 20000) {
          LocalDate.of(1899, 12, 30).plusDays(excelSerial.toLong()).toEpochDay()
        } else {
          LocalDate.now().toEpochDay()
        }
      }
  }

  private fun parseSharedStrings(bytes: ByteArray): List<String> {
    val result = mutableListOf<String>()
    val parser = newSafePullParser()
    parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
    var inSi = false
    val current = StringBuilder()
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
      when (event) {
        XmlPullParser.START_TAG -> {
          if (parser.name == "si") {
            inSi = true
            current.clear()
          } else if (inSi && parser.name == "t") {
            current.append(parser.nextText())
          }
        }
        XmlPullParser.END_TAG -> {
          if (parser.name == "si") {
            inSi = false
            result.add(current.toString())
          }
        }
      }
      event = parser.next()
    }
    return result
  }

  private fun parseWorkbookTargets(
    workbookBytes: ByteArray?,
    relsBytes: ByteArray?,
  ): Map<String, String> {
    if (workbookBytes == null || relsBytes == null) {
      return mapOf(
        "Summary" to "xl/worksheets/sheet1.xml",
        "Members" to "xl/worksheets/sheet2.xml",
        "Meals" to "xl/worksheets/sheet3.xml",
        "Transactions" to "xl/worksheets/sheet4.xml",
      )
    }
    val relsMap = mutableMapOf<String, String>()
    val relParser = newSafePullParser()
    relParser.setInput(ByteArrayInputStream(relsBytes), "UTF-8")
    var relEvent = relParser.eventType
    while (relEvent != XmlPullParser.END_DOCUMENT) {
      if (relEvent == XmlPullParser.START_TAG && relParser.name == "Relationship") {
        val id = relParser.getAttributeValue(null, "Id")
        val target = relParser.getAttributeValue(null, "Target")?.replace('\\', '/')?.trimStart('/')
        if (id != null && target != null && target.split('/').none { it == ".." }) {
          relsMap[id] = if (target.startsWith("xl/")) target else "xl/$target"
        }
      }
      relEvent = relParser.next()
    }

    val result = linkedMapOf<String, String>()
    val wbParser = newSafePullParser()
    wbParser.setInput(ByteArrayInputStream(workbookBytes), "UTF-8")
    var wbEvent = wbParser.eventType
    while (wbEvent != XmlPullParser.END_DOCUMENT) {
      if (wbEvent == XmlPullParser.START_TAG && wbParser.name == "sheet") {
        val name = wbParser.getAttributeValue(null, "name")
        val rid =
          wbParser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
            ?: wbParser.getAttributeValue(null, "r:id")
        val target = relsMap[rid]
        if (name != null && target != null) {
          result[name] = target
        }
      }
      wbEvent = wbParser.next()
    }
    return result
  }

  private fun parseSheetRows(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    val parser = newSafePullParser()
    parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
    var currentRow = mutableListOf<String>()
    var cellType: String? = null
    var cellColIndex = 0
    var cellValue = ""
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
      when (event) {
        XmlPullParser.START_TAG -> {
          when (parser.name) {
            "row" -> currentRow = mutableListOf()
            "c" -> {
              cellType = parser.getAttributeValue(null, "t")
              val ref = parser.getAttributeValue(null, "r") ?: ""
              cellColIndex = columnIndexFromRef(ref, currentRow.size)
              cellValue = ""
            }
            "v" -> cellValue = parser.nextText()
            "t" -> if (cellType == "inlineStr") cellValue = parser.nextText()
          }
        }
        XmlPullParser.END_TAG -> {
          when (parser.name) {
            "c" -> {
              val resolved =
                when (cellType) {
                  "s" -> sharedStrings.getOrNull(cellValue.toIntOrNull() ?: -1) ?: ""
                  else -> cellValue
                }
              while (currentRow.size < cellColIndex) {
                currentRow.add("")
              }
              currentRow.add(resolved)
            }
            "row" -> {
              if (rows.size >= MAX_SHEET_ROWS) {
                throw IllegalArgumentException("Workbook exceeds the maximum supported row count ($MAX_SHEET_ROWS).")
              }
              rows.add(currentRow)
            }
          }
        }
      }
      event = parser.next()
    }
    return rows
  }

  private fun columnIndexFromRef(ref: String, fallback: Int): Int {
    val letters = ref.takeWhile { it.isLetter() }
    if (letters.isEmpty()) return fallback
    var index = 0
    for (ch in letters.uppercase()) {
      index = index * 26 + (ch - 'A' + 1)
    }
    return (index - 1).coerceAtLeast(0)
  }

  private fun writeZipEntry(zip: ZipOutputStream, name: String, content: String) {
    zip.putNextEntry(ZipEntry(name))
    zip.write(content.toByteArray(Charsets.UTF_8))
    zip.closeEntry()
  }

  private fun contentTypesXml(sheetCount: Int): String {
    val overrides =
      (1..sheetCount).joinToString("\n") { idx ->
        """  <Override PartName="/xl/worksheets/sheet$idx.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
      }
    return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
$overrides
</Types>"""
  }

  private fun rootRelsXml(): String =
    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

  private fun workbookXml(sheets: List<SheetData>): String {
    val sheetTags =
      sheets.mapIndexed { index, sheet ->
        """    <sheet name="${escapeXml(sheet.name)}" sheetId="${index + 1}" r:id="rId${index + 1}"/>"""
      }.joinToString("\n")
    return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
$sheetTags
  </sheets>
</workbook>"""
  }

  private fun workbookRelsXml(sheetCount: Int): String {
    val sheetRels =
      (1..sheetCount).joinToString("\n") { idx ->
        """  <Relationship Id="rId$idx" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$idx.xml"/>"""
      }
    val stylesId = sheetCount + 1
    return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$sheetRels
  <Relationship Id="rId$stylesId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""
  }

  private fun stylesXml(): String =
    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="2">
    <font><sz val="11"/><name val="Calibri"/></font>
    <font><b/><sz val="11"/><name val="Calibri"/></font>
  </fonts>
  <fills count="2">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
  </fills>
  <borders count="1">
    <border><left/><right/><top/><bottom/><diagonal/></border>
  </borders>
  <cellStyleXfs count="1">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
  </cellStyleXfs>
  <cellXfs count="2">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
  </cellXfs>
</styleSheet>"""

  private fun sheetXml(rows: List<List<Any>>): String {
    val sb = StringBuilder()
    sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
    sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
    rows.forEachIndexed { rowIdx, row ->
      val r = rowIdx + 1
      sb.append("""<row r="$r">""")
      row.forEachIndexed { colIdx, value ->
        val ref = "${columnLetter(colIdx)}$r"
        val style = if (rowIdx == 0) """ s="1"""" else ""
        when (value) {
          is Number -> {
            val numeric = value.toDouble()
            if (numeric.isFinite()) {
              sb.append("""<c r="$ref"$style><v>$numeric</v></c>""")
            } else {
              val text = escapeXml(value.toString())
              sb.append("""<c r="$ref"$style t="inlineStr"><is><t>$text</t></is></c>""")
            }
          }
          else -> {
            val text = escapeXml(value.toString())
            sb.append("""<c r="$ref"$style t="inlineStr"><is><t>$text</t></is></c>""")
          }
        }
      }
      sb.append("</row>")
    }
    sb.append("</sheetData></worksheet>")
    return sb.toString()
  }

  private fun columnLetter(index: Int): String {
    var n = index
    val sb = StringBuilder()
    while (n >= 0) {
      sb.append(('A'.code + (n % 26)).toChar())
      n = (n / 26) - 1
    }
    return sb.reverse().toString()
  }

  private fun stripInvalidXmlChars(raw: String): String =
    buildString(raw.length) {
      for (ch in raw) {
        if (ch == '\t' || ch == '\n' || ch == '\r' || (ch in '\u0020'..'\uD7FF') || (ch in '\uE000'..'\uFFFD')) {
          append(ch)
        }
      }
    }

  private fun escapeXml(raw: String): String =
    stripInvalidXmlChars(raw)
      .replace("&", "&amp;")
      .replace("<", "&lt;")
      .replace(">", "&gt;")
      .replace("\"", "&quot;")
      .replace("'", "&apos;")
}
