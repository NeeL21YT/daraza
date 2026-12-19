package com.daraza.app.data.backup

import com.daraza.app.ai.action.NameMatcher
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.util.AmountInput
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

sealed interface SpreadsheetExportResult {
    data class Success(val borrowers: Int, val loans: Int, val repayments: Int) : SpreadsheetExportResult
    data class Failure(val message: String) : SpreadsheetExportResult
}

sealed interface SpreadsheetImportResult {
    data class Success(
        val borrowersImported: Int,
        val loansImported: Int,
        val repaymentsImported: Int,
        val skippedRows: Int,
    ) : SpreadsheetImportResult

    data class Failure(val message: String) : SpreadsheetImportResult
}

/**
 * Pure Kotlin CSV (UTF-8 BOM, RFC-4180) and Excel OOXML (.xlsx) export/import over Daraza's real
 * lending repositories. Imported records pass through domain validation and deduplication without
 * inventing defaults for missing financial amounts, dates, or rates.
 */
class LedgerSpreadsheetService(
    private val portfolio: PortfolioRepository,
    private val borrowers: BorrowerRepository,
    private val loans: LoanRepository,
    private val repayments: RepaymentRepository,
    private val clock: Clock,
) {
    private val mutex = Mutex()

    suspend fun exportCsv(destination: OutputStream): SpreadsheetExportResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val snapshot = loadSnapshot()
                    val sb = StringBuilder()
                    sb.append('\uFEFF')
                    sb.appendLine(CSV_HEADERS.joinToString(",") { csvCell(it) })
                    snapshot.borrowers.forEach { b ->
                        val row = listOf(
                            "Borrower",
                            b.name,
                            b.phoneNumber.orEmpty(),
                            b.email.orEmpty(),
                            b.address.orEmpty(),
                            formatBoolean(b.isArchived),
                            "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "",
                            b.notes.orEmpty(),
                        )
                        sb.appendLine(row.joinToString(",") { csvCell(it) })
                    }
                    snapshot.loans.forEach { entry ->
                        val l = entry.loan
                        val c = entry.config
                        val row = listOf(
                            "Loan",
                            entry.borrowerName,
                            entry.borrowerPhone.orEmpty(),
                            "", "", "",
                            AmountInput.toFieldText(l.principal),
                            l.lendingDate.toString(),
                            formatLoanType(l.loanType),
                            l.maturityDate?.toString().orEmpty(),
                            c?.calculationType?.let(::formatInterestType).orEmpty(),
                            c?.rate?.stripTrailingZeros()?.toPlainString().orEmpty(),
                            c?.ratePeriod?.let(::formatRatePeriod).orEmpty(),
                            c?.customPeriodDays?.toString().orEmpty(),
                            c?.dayCountConvention?.let(::formatDayCount).orEmpty(),
                            c?.compoundingFrequency?.let(::formatCompounding).orEmpty(),
                            c?.repaymentAllocation?.let(::formatAllocation).orEmpty(),
                            c?.overdueRateEnabled?.let(::formatBoolean).orEmpty(),
                            c?.overdueRate?.stripTrailingZeros()?.toPlainString().orEmpty(),
                            "", "", "",
                            entry.statusLabel,
                            entry.outstandingText,
                            l.notes.orEmpty(),
                        )
                        sb.appendLine(row.joinToString(",") { csvCell(it) })
                    }
                    snapshot.repayments.forEach { rep ->
                        val r = rep.repayment
                        val row = listOf(
                            "Repayment",
                            rep.borrowerName,
                            "",
                            "", "", "",
                            AmountInput.toFieldText(r.amount),
                            r.repaymentDate.toString(),
                            "", "", "", "", "", "", "", "", "", "", "",
                            formatPaymentMethod(r.paymentMethod),
                            r.reference.orEmpty(),
                            formatBoolean(r.isReversed),
                            "",
                            AmountInput.toFieldText(rep.loanPrincipal),
                            buildRepaymentNotes(rep.loanLendingDate, r.notes),
                        )
                        sb.appendLine(row.joinToString(",") { csvCell(it) })
                    }
                    destination.use { out ->
                        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    SpreadsheetExportResult.Success(
                        borrowers = snapshot.borrowers.size,
                        loans = snapshot.loans.size,
                        repayments = snapshot.repayments.size,
                    )
                } catch (e: Exception) {
                    SpreadsheetExportResult.Failure(e.message ?: "CSV export failed")
                }
            }
        }

    suspend fun exportXlsx(destination: OutputStream): SpreadsheetExportResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val snapshot = loadSnapshot()
                    val borrowerRows = buildList {
                        add(XLSX_BORROWER_HEADERS)
                        snapshot.borrowers.forEach { b ->
                            add(listOf(b.name, b.phoneNumber.orEmpty(), b.email.orEmpty(), b.address.orEmpty(), formatBoolean(b.isArchived), b.notes.orEmpty()))
                        }
                    }
                    val loanRows = buildList {
                        add(XLSX_LOAN_HEADERS)
                        snapshot.loans.forEach { e ->
                            val l = e.loan
                            val c = e.config
                            add(
                                listOf(
                                    e.borrowerName,
                                    e.borrowerPhone.orEmpty(),
                                    AmountInput.toFieldText(l.principal),
                                    l.lendingDate.toString(),
                                    formatLoanType(l.loanType),
                                    l.maturityDate?.toString().orEmpty(),
                                    c?.calculationType?.let(::formatInterestType).orEmpty(),
                                    c?.rate?.stripTrailingZeros()?.toPlainString().orEmpty(),
                                    c?.ratePeriod?.let(::formatRatePeriod).orEmpty(),
                                    c?.customPeriodDays?.toString().orEmpty(),
                                    c?.dayCountConvention?.let(::formatDayCount).orEmpty(),
                                    c?.compoundingFrequency?.let(::formatCompounding).orEmpty(),
                                    c?.repaymentAllocation?.let(::formatAllocation).orEmpty(),
                                    c?.overdueRateEnabled?.let(::formatBoolean).orEmpty(),
                                    c?.overdueRate?.stripTrailingZeros()?.toPlainString().orEmpty(),
                                    e.statusLabel,
                                    e.outstandingText,
                                    l.notes.orEmpty(),
                                ),
                            )
                        }
                    }
                    val repaymentRows = buildList {
                        add(XLSX_REPAYMENT_HEADERS)
                        snapshot.repayments.forEach { rep ->
                            val r = rep.repayment
                            add(
                                listOf(
                                    rep.borrowerName,
                                    rep.loanLendingDate.toString(),
                                    AmountInput.toFieldText(rep.loanPrincipal),
                                    r.repaymentDate.toString(),
                                    AmountInput.toFieldText(r.amount),
                                    formatPaymentMethod(r.paymentMethod),
                                    r.reference.orEmpty(),
                                    formatBoolean(r.isReversed),
                                    r.notes.orEmpty(),
                                ),
                            )
                        }
                    }
                    destination.use { out ->
                        writeWorkbook(
                            out,
                            sheets = listOf(
                                XlsxSheet("Borrowers", borrowerRows, emptySet()),
                                XlsxSheet("Loans", loanRows, setOf(2, 7, 14, 16)),
                                XlsxSheet("Repayments", repaymentRows, setOf(2, 4)),
                            ),
                        )
                    }
                    SpreadsheetExportResult.Success(
                        borrowers = snapshot.borrowers.size,
                        loans = snapshot.loans.size,
                        repayments = snapshot.repayments.size,
                    )
                } catch (e: Exception) {
                    SpreadsheetExportResult.Failure(e.message ?: "Excel export failed")
                }
            }
        }

    suspend fun importCsv(source: InputStream): SpreadsheetImportResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val bytes = readBounded(source, MAX_ENTRY_BYTES)
                    val text = bytes.toString(StandardCharsets.UTF_8).removePrefix("\uFEFF")
                    val rows = parseCsvRows(text)
                    if (rows.size < 2) {
                        return@withContext SpreadsheetImportResult.Failure("CSV file has no data rows")
                    }
                    val borrowerTable = mutableListOf<Map<String, String>>()
                    val loanTable = mutableListOf<Map<String, String>>()
                    val repaymentTable = mutableListOf<Map<String, String>>()
                    val mapped = mapHeaderRows(rows)
                    mapped.forEach { map ->
                        val kind = firstVal(map, "record_type", "type", "record")?.trim()?.uppercase(Locale.US)
                        when (kind) {
                            "BORROWER" -> borrowerTable += map
                            "REPAYMENT", "PAYMENT" -> repaymentTable += map
                            "LOAN" -> loanTable += map
                            else -> {
                                when {
                                    firstVal(map, "payment_date", "repayment_date", "amount_paid_inr") != null -> repaymentTable += map
                                    firstVal(map, "principal_inr", "principal", "amount_inr", "amount") != null -> loanTable += map
                                    firstVal(map, "borrower_name", "name", "borrower") != null -> borrowerTable += map
                                }
                            }
                        }
                    }
                    applyImport(borrowerTable, loanTable, repaymentTable)
                } catch (e: Exception) {
                    SpreadsheetImportResult.Failure(e.message ?: "Invalid CSV file")
                }
            }
        }

    suspend fun importXlsx(source: InputStream): SpreadsheetImportResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val entries = unzipEntries(source)
                    val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseSharedStrings).orEmpty()
                    val sheetMap = resolveSheets(entries)
                    val borrowerTable = mutableListOf<Map<String, String>>()
                    val loanTable = mutableListOf<Map<String, String>>()
                    val repaymentTable = mutableListOf<Map<String, String>>()
                    sheetMap.forEach { (sheetName, path) ->
                        val xml = entries[path] ?: return@forEach
                        val table = parseWorksheet(xml, sharedStrings)
                        if (table.size < 2) return@forEach
                        val mapped = mapHeaderRows(table)
                        val lower = sheetName.lowercase(Locale.US)
                        when {
                            "borrower" in lower -> borrowerTable += mapped
                            "repayment" in lower || "payment" in lower -> repaymentTable += mapped
                            "loan" in lower -> loanTable += mapped
                            else -> mapped.forEach { m ->
                                when {
                                    firstVal(m, "payment_date", "repayment_date", "amount_paid_inr") != null -> repaymentTable += m
                                    firstVal(m, "principal_inr", "principal", "amount_inr", "amount") != null -> loanTable += m
                                    firstVal(m, "borrower_name", "name", "borrower") != null -> borrowerTable += m
                                }
                            }
                        }
                    }
                    if (borrowerTable.isEmpty() && loanTable.isEmpty() && repaymentTable.isEmpty()) {
                        return@withContext SpreadsheetImportResult.Failure("No valid Daraza sheets or rows found in workbook")
                    }
                    applyImport(borrowerTable, loanTable, repaymentTable)
                } catch (e: Exception) {
                    SpreadsheetImportResult.Failure(e.message ?: "Invalid Excel workbook")
                }
            }
        }

    private suspend fun applyImport(
        borrowerRows: List<Map<String, String>>,
        loanRows: List<Map<String, String>>,
        repaymentRows: List<Map<String, String>>,
    ): SpreadsheetImportResult {
        val allBorrowers = borrowers.observeBorrowers(includeArchived = true).first().toMutableList()
        var borrowersAdded = 0
        var loansAdded = 0
        var repaymentsAdded = 0
        var skipped = 0

        suspend fun ensureBorrower(name: String, phone: String?, email: String?, address: String?, notes: String?): Borrower? {
            val cleanName = name.trim()
            if (cleanName.isEmpty()) return null
            val existing = findMatchingBorrower(allBorrowers, cleanName, phone)
            if (existing != null) return existing
            val res = borrowers.createBorrower(
                NewBorrower(
                    name = cleanName,
                    phoneNumber = phone?.trim()?.takeIf { it.isNotEmpty() },
                    email = email?.trim()?.takeIf { it.isNotEmpty() },
                    address = address?.trim()?.takeIf { it.isNotEmpty() },
                    notes = notes?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
            val created = res.getOrNull() ?: return null
            allBorrowers += created
            borrowersAdded++
            return created
        }

        // 1. Borrowers
        for (row in borrowerRows) {
            val name = firstVal(row, "borrower_name", "name", "borrower")?.trim().orEmpty()
            val phone = firstVal(row, "phone", "phone_number")?.trim()?.takeIf { it.isNotEmpty() }
            val existing = findMatchingBorrower(allBorrowers, name, phone)
            if (existing != null || name.isEmpty()) {
                skipped++
                continue
            }
            val created = ensureBorrower(
                name = name,
                phone = phone,
                email = firstVal(row, "email"),
                address = firstVal(row, "address"),
                notes = firstVal(row, "notes"),
            )
            if (created == null) {
                skipped++
            } else if (parseBoolean(firstVal(row, "archived", "is_archived"))) {
                borrowers.archiveBorrower(created.id)
            }
        }

        // 2. Loans
        val existingLoans = loans.observeLoans().first().toMutableList()
        val loanSignature = existingLoans.map { Triple(it.borrowerId, it.lendingDate, it.principal.amountInPaise) }.toMutableSet()

        for (row in loanRows) {
            val borrowerName = firstVal(row, "borrower_name", "borrower", "name")?.trim().orEmpty()
            val phone = firstVal(row, "phone", "phone_number")
            val principal = parseMoney(firstVal(row, "principal_inr", "principal", "amount_inr", "amount"))
            val lendingDate = parseDate(firstVal(row, "lending_date", "loan_lending_date", "date", "start_date"))
            val rate = parseDecimal(firstVal(row, "interest_rate_percent", "rate_percent", "rate", "interest_rate"))
            if (borrowerName.isEmpty() || principal == null || !principal.isPositive || lendingDate == null || rate == null || rate <= BigDecimal.ZERO) {
                skipped++
                continue
            }
            val borrower = ensureBorrower(borrowerName, phone, null, null, null)
            if (borrower == null) {
                skipped++
                continue
            }
            val sig = Triple(borrower.id, lendingDate, principal.amountInPaise)
            if (sig in loanSignature) {
                skipped++
                continue
            }
            val maturity = parseDate(firstVal(row, "maturity_date", "due_date"))
            val loanType = parseEnum<LoanType>(firstVal(row, "loan_type"))
                ?: if (maturity != null) LoanType.FIXED_TERM else LoanType.OPEN_ENDED
            val ratePeriod = parseEnum<InterestRatePeriod>(firstVal(row, "rate_period")) ?: InterestRatePeriod.MONTHLY
            val calcType = parseEnum<InterestCalculationType>(firstVal(row, "interest_type", "calculation_type"))
                ?: InterestCalculationType.SIMPLE
            val dayCount = parseDayCount(firstVal(row, "day_count_basis", "day_count", "day_count_convention"))
                ?: InterestConfiguration.defaultDayCountFor(ratePeriod)
            val compounding = parseEnum<CompoundingFrequency>(firstVal(row, "compounding", "compounding_frequency"))
                ?: if (calcType == InterestCalculationType.COMPOUND) CompoundingFrequency.MONTHLY else CompoundingFrequency.NONE
            val allocation = parseEnum<RepaymentAllocation>(firstVal(row, "allocation", "repayment_allocation"))
                ?: RepaymentAllocation.INTEREST_FIRST
            val customDays = firstVal(row, "custom_period_days")?.toIntOrNull()
            val overdueEnabled = parseBoolean(firstVal(row, "overdue_rate_enabled"))
            val overdueRate = if (overdueEnabled) parseDecimal(firstVal(row, "overdue_rate_percent", "overdue_rate")) else null

            val config = InterestConfiguration(
                id = "",
                calculationType = calcType,
                rate = rate,
                ratePeriod = ratePeriod,
                customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) customDays else null,
                dayCountConvention = dayCount,
                compoundingFrequency = if (calcType == InterestCalculationType.COMPOUND) compounding else CompoundingFrequency.NONE,
                repaymentAllocation = allocation,
                overdueRateEnabled = overdueEnabled && loanType == LoanType.FIXED_TERM,
                overdueRate = if (overdueEnabled && loanType == LoanType.FIXED_TERM) overdueRate else null,
                effectiveDate = lendingDate,
                createdAt = Instant.now(clock),
            )
            val created = loans.createLoanWithConfiguration(
                NewLoanRequest(
                    requestId = UUID.randomUUID().toString(),
                    borrowerId = borrower.id,
                    principal = principal,
                    lendingDate = lendingDate,
                    loanType = loanType,
                    maturityDate = if (loanType == LoanType.FIXED_TERM) maturity else null,
                    configuration = config,
                    notes = firstVal(row, "notes")?.trim()?.takeIf { it.isNotEmpty() },
                ),
            ).getOrNull()
            if (created == null) {
                skipped++
            } else {
                existingLoans += created
                loanSignature += sig
                loansAdded++
            }
        }

        // 3. Repayments
        val repaymentSignature = mutableSetOf<Triple<String, LocalDate, Long>>()
        for (loan in existingLoans) {
            repayments.getRepayments(loan.id, includeReversed = false).getOrNull().orEmpty().forEach { r ->
                repaymentSignature += Triple(loan.id, r.repaymentDate, r.amount.amountInPaise)
            }
        }

        val sortedRepayments = repaymentRows.sortedBy { parseDate(firstVal(it, "payment_date", "repayment_date", "date")) ?: LocalDate.MIN }
        for (row in sortedRepayments) {
            if (parseBoolean(firstVal(row, "reversed", "is_reversed"))) {
                skipped++
                continue
            }
            val borrowerName = firstVal(row, "borrower_name", "borrower", "name")?.trim().orEmpty()
            val borrower = findMatchingBorrower(allBorrowers, borrowerName, firstVal(row, "phone"))
            val payDate = parseDate(firstVal(row, "payment_date", "repayment_date", "date"))
            val amount = parseMoney(firstVal(row, "amount_paid_inr", "amount_inr", "amount", "payment_amount"))
            if (borrower == null || payDate == null || amount == null || !amount.isPositive) {
                skipped++
                continue
            }
            val loanNotesRaw = firstVal(row, "notes").orEmpty()
            val (encodedLendingDate, cleanNotes) = extractCsvRepaymentNotes(loanNotesRaw)
            val targetLendingDate = parseDate(firstVal(row, "loan_lending_date", "lending_date")) ?: encodedLendingDate
            val targetPrincipal = parseMoney(
                firstVal(
                    row,
                    "loan_principal_inr",
                    "outstanding_or_loan_principal_inr",
                    "outstanding_balance_inr",
                    "principal_inr",
                    "principal",
                    "outstanding_inr",
                ),
            )
            val candidateLoans = existingLoans.filter { it.borrowerId == borrower.id }
            val matchedLoan = when {
                targetLendingDate != null && targetPrincipal != null ->
                    candidateLoans.firstOrNull { it.lendingDate == targetLendingDate && it.principal == targetPrincipal }
                        ?: candidateLoans.firstOrNull { it.lendingDate == targetLendingDate }
                targetLendingDate != null -> candidateLoans.firstOrNull { it.lendingDate == targetLendingDate }
                candidateLoans.size == 1 -> candidateLoans.single()
                else -> null
            }
            if (matchedLoan == null) {
                skipped++
                continue
            }
            val repSig = Triple(matchedLoan.id, payDate, amount.amountInPaise)
            if (repSig in repaymentSignature) {
                skipped++
                continue
            }
            val method = parseEnum<PaymentMethod>(firstVal(row, "payment_method", "method")) ?: PaymentMethod.CASH
            val recorded = repayments.recordRepayment(
                NewRepayment(
                    loanId = matchedLoan.id,
                    amount = amount,
                    repaymentDate = payDate,
                    paymentMethod = method,
                    reference = firstVal(row, "reference")?.trim()?.takeIf { it.isNotEmpty() },
                    notes = cleanNotes?.trim()?.takeIf { it.isNotEmpty() },
                ),
            ).getOrNull()
            if (recorded == null) {
                skipped++
            } else {
                repaymentSignature += repSig
                repaymentsAdded++
            }
        }

        return SpreadsheetImportResult.Success(
            borrowersImported = borrowersAdded,
            loansImported = loansAdded,
            repaymentsImported = repaymentsAdded,
            skippedRows = skipped,
        )
    }

    private suspend fun loadSnapshot(): Snapshot {
        val view = portfolio.observePortfolio(flowOf(LocalDate.now(clock))).first()
        val allBorrowers = borrowers.observeBorrowers(includeArchived = true).first().sortedBy { it.name.lowercase(Locale.US) }
        val borrowerMap = allBorrowers.associateBy { it.id }
        val portfolioLoans = view.loans.associateBy { it.loan.id }
        val allLoans = loans.observeLoans().first().sortedByDescending { it.lendingDate }
        val loanEntries = allLoans.map { loan ->
            val cfg = loans.getInterestConfigurations(loan.id).getOrNull()?.lastOrNull()
            val summary = portfolioLoans[loan.id]
            val borrower = borrowerMap[loan.borrowerId]
            LoanExportRow(
                loan = loan,
                borrowerName = borrower?.name ?: summary?.borrowerName.orEmpty(),
                borrowerPhone = borrower?.phoneNumber,
                config = cfg,
                statusLabel = formatLoanStatus((summary?.status ?: loan.status).name),
                outstandingText = summary?.balance?.totalOutstanding?.let { AmountInput.toFieldText(it) } ?: "",
            )
        }
        val repaymentEntries = allLoans.flatMap { loan ->
            val borrowerName = borrowerMap[loan.borrowerId]?.name.orEmpty()
            repayments.getRepayments(loan.id, includeReversed = true).getOrNull().orEmpty().map { r ->
                RepaymentExportRow(
                    repayment = r,
                    borrowerName = borrowerName,
                    loanLendingDate = loan.lendingDate,
                    loanPrincipal = loan.principal,
                )
            }
        }.sortedByDescending { it.repayment.repaymentDate }
        return Snapshot(allBorrowers, loanEntries, repaymentEntries)
    }

    private data class LoanExportRow(
        val loan: Loan,
        val borrowerName: String,
        val borrowerPhone: String?,
        val config: InterestConfiguration?,
        val statusLabel: String,
        val outstandingText: String,
    )

    private data class RepaymentExportRow(
        val repayment: Repayment,
        val borrowerName: String,
        val loanLendingDate: LocalDate,
        val loanPrincipal: Money,
    )

    private data class Snapshot(
        val borrowers: List<Borrower>,
        val loans: List<LoanExportRow>,
        val repayments: List<RepaymentExportRow>,
    )

    private fun findMatchingBorrower(list: List<Borrower>, name: String, phone: String?): Borrower? {
        val cleanPhone = phone?.filter(Char::isDigit)?.takeIf { it.length >= 6 }
        if (cleanPhone != null) {
            list.firstOrNull { it.phoneNumber?.filter(Char::isDigit)?.endsWith(cleanPhone) == true }?.let { return it }
        }
        list.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }?.let { return it }
        val m = NameMatcher.find(name, list.map { it.id to it.name })
        if (m.quality == NameMatcher.Quality.EXACT && m.ids.size == 1) {
            return list.firstOrNull { it.id == m.ids.single() }
        }
        return null
    }

    private fun buildRepaymentNotes(lendingDate: LocalDate, notes: String?): String =
        if (notes.isNullOrBlank()) "[loan:$lendingDate]" else "[loan:$lendingDate] $notes"

    private fun extractCsvRepaymentNotes(raw: String): Pair<LocalDate?, String?> {
        val m = LOAN_DATE_PREFIX.matchEntire(raw.trim()) ?: return null to raw.takeIf { it.isNotBlank() }
        return parseDate(m.groupValues[1]) to m.groupValues[2].takeIf { it.isNotBlank() }
    }

    // ========================================================================= CSV helpers

    private fun csvCell(value: String): String {
        val safe = if (value.startsWith("=") || value.startsWith("+") || value.startsWith("@")) "'$value" else value
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    private fun parseCsvRows(input: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < input.length && input[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow += field.toString()
                        field.setLength(0)
                    }
                    '\r' -> Unit
                    '\n' -> {
                        currentRow += field.toString()
                        field.setLength(0)
                        if (currentRow.any { it.isNotBlank() }) rows += currentRow.toList()
                        currentRow.clear()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString()
            if (currentRow.any { it.isNotBlank() }) rows += currentRow.toList()
        }
        return rows
    }

    private fun mapHeaderRows(table: List<List<String>>): List<Map<String, String>> {
        val headers = table.first().map { normalizeHeader(it) }
        return table.drop(1).mapNotNull { row ->
            if (row.all { it.isBlank() }) return@mapNotNull null
            buildMap {
                headers.forEachIndexed { idx, key ->
                    if (key.isNotEmpty() && idx < row.size) {
                        put(key, row[idx].trim())
                    }
                }
            }
        }
    }

    private fun normalizeHeader(raw: String): String =
        raw.trim()
            .lowercase(Locale.US)
            .replace("%", "percent")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')

    private fun firstVal(map: Map<String, String>, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> map[k]?.trim()?.takeIf { it.isNotEmpty() } }

    private fun formatBoolean(value: Boolean): String = if (value) "Yes" else "No"

    private fun formatLoanType(type: LoanType): String = when (type) {
        LoanType.OPEN_ENDED -> "Open Ended"
        LoanType.FIXED_TERM -> "Fixed Term"
    }

    private fun formatInterestType(type: InterestCalculationType): String = when (type) {
        InterestCalculationType.SIMPLE -> "Simple"
        InterestCalculationType.COMPOUND -> "Compound"
    }

    private fun formatRatePeriod(period: InterestRatePeriod): String = when (period) {
        InterestRatePeriod.DAILY -> "Daily"
        InterestRatePeriod.WEEKLY -> "Weekly"
        InterestRatePeriod.MONTHLY -> "Monthly"
        InterestRatePeriod.QUARTERLY -> "Quarterly"
        InterestRatePeriod.HALF_YEARLY -> "Half Yearly"
        InterestRatePeriod.YEARLY -> "Yearly"
        InterestRatePeriod.CUSTOM -> "Custom"
    }

    private fun formatDayCount(convention: DayCountConvention): String = when (convention) {
        DayCountConvention.THIRTY_360 -> "30/360"
        DayCountConvention.ACTUAL_365 -> "Actual/365"
        DayCountConvention.ACTUAL_360 -> "Actual/360"
        DayCountConvention.ACTUAL_ACTUAL -> "Actual/Actual"
    }

    private fun formatCompounding(freq: CompoundingFrequency): String = when (freq) {
        CompoundingFrequency.NONE -> "None"
        CompoundingFrequency.DAILY -> "Daily"
        CompoundingFrequency.WEEKLY -> "Weekly"
        CompoundingFrequency.MONTHLY -> "Monthly"
        CompoundingFrequency.QUARTERLY -> "Quarterly"
        CompoundingFrequency.HALF_YEARLY -> "Half Yearly"
        CompoundingFrequency.YEARLY -> "Yearly"
        CompoundingFrequency.ANNIVERSARY -> "Anniversary"
    }

    private fun formatAllocation(allocation: RepaymentAllocation): String = when (allocation) {
        RepaymentAllocation.INTEREST_FIRST -> "Interest First"
        RepaymentAllocation.PRINCIPAL_FIRST -> "Principal First"
        RepaymentAllocation.PROPORTIONAL -> "Proportional"
    }

    private fun formatPaymentMethod(method: PaymentMethod): String = when (method) {
        PaymentMethod.CASH -> "Cash"
        PaymentMethod.UPI -> "UPI"
        PaymentMethod.BANK_TRANSFER -> "Bank Transfer"
        PaymentMethod.OTHER -> "Other"
    }

    private fun formatLoanStatus(raw: String): String = when (raw.uppercase(Locale.US)) {
        "DRAFT" -> "Draft"
        "ACTIVE" -> "Active"
        "MATURED" -> "Matured"
        "OVERDUE" -> "Overdue"
        "SETTLED" -> "Settled"
        "CANCELLED" -> "Cancelled"
        else -> raw
    }

    // ========================================================================= XLSX writer (OOXML ZIP)

    private data class XlsxSheet(
        val name: String,
        val rows: List<List<String>>,
        val numericCols: Set<Int>,
    )

    private fun writeWorkbook(output: OutputStream, sheets: List<XlsxSheet>) {
        ZipOutputStream(output).use { zip ->
            zip.writeEntry("[Content_Types].xml", contentTypesXml(sheets.size))
            zip.writeEntry("_rels/.rels", rootRelsXml())
            zip.writeEntry("xl/workbook.xml", workbookXml(sheets))
            zip.writeEntry("xl/_rels/workbook.xml.rels", workbookRelsXml(sheets.size))
            zip.writeEntry("xl/styles.xml", stylesXml())
            sheets.forEachIndexed { index, sheet ->
                zip.writeEntry("xl/worksheets/sheet${index + 1}.xml", worksheetXml(sheet))
            }
        }
    }

    private fun ZipOutputStream.writeEntry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(StandardCharsets.UTF_8))
        closeEntry()
    }

    private fun contentTypesXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("""</Types>""")
    }

    private fun rootRelsXml(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
            """</Relationships>"""

    private fun workbookXml(sheets: List<XlsxSheet>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
        append("""<sheets>""")
        sheets.forEachIndexed { idx, s ->
            append("""<sheet name="${xmlEscape(s.name)}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>""")
        }
        append("""</sheets></workbook>""")
    }

    private fun workbookRelsXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        append("""<Relationship Id="rId${sheetCount + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("""</Relationships>""")
    }

    private fun stylesXml(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FF0B5533"/><name val="Calibri"/></font></fonts>""" +
            """<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE7F3EA"/></patternFill></fill></fills>""" +
            """<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""" +
            """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
            """<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/></cellXfs>""" +
            """</styleSheet>"""

    private fun worksheetXml(sheet: XlsxSheet): String = buildString {
        val colCount = sheet.rows.maxOfOrNull { it.size } ?: 0
        val widths = IntArray(colCount) { cIdx ->
            val maxLen = sheet.rows.maxOfOrNull { r -> r.getOrNull(cIdx)?.length ?: 0 } ?: 10
            (maxLen + 4).coerceIn(12, 40)
        }
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        if (colCount > 0) {
            append("<cols>")
            widths.forEachIndexed { idx, w ->
                val col = idx + 1
                append("""<col min="$col" max="$col" width="$w" customWidth="1"/>""")
            }
            append("</cols>")
        }
        append("<sheetData>")
        sheet.rows.forEachIndexed { rIdx, row ->
            val rowNum = rIdx + 1
            append("""<row r="$rowNum">""")
            row.forEachIndexed { cIdx, raw ->
                val ref = "${colLetter(cIdx)}$rowNum"
                val styleAttr = if (rIdx == 0) """ s="1"""" else ""
                val isNum = rIdx > 0 && cIdx in sheet.numericCols && raw.isNotEmpty() && raw.toBigDecimalOrNull() != null
                if (isNum) {
                    append("""<c r="$ref"$styleAttr><v>$raw</v></c>""")
                } else {
                    append("""<c r="$ref"$styleAttr t="inlineStr"><is><t xml:space="preserve">${xmlEscape(raw)}</t></is></c>""")
                }
            }
            append("""</row>""")
        }
        append("""</sheetData></worksheet>""")
    }

    private fun colLetter(index: Int): String {
        val sb = StringBuilder()
        var n = index + 1
        while (n > 0) {
            n--
            sb.insert(0, ('A'.code + (n % 26)).toChar())
            n /= 26
        }
        return sb.toString()
    }

    private fun xmlEscape(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (ch.code >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') append(ch)
            }
        }
    }

    // ========================================================================= XLSX reader

    private fun unzipEntries(source: InputStream): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(source).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val entryName = entry.name.trimStart('/')
                if (!entry.isDirectory && entryName.endsWith(".xml", ignoreCase = true) || entryName.endsWith(".rels", ignoreCase = true)) {
                    val data = readBounded(zip, MAX_ENTRY_BYTES)
                    total += data.size
                    if (total > MAX_WORKBOOK_BYTES) throw IllegalArgumentException("Workbook is too large")
                    result[entryName] = data
                }
                zip.closeEntry()
            }
        }
        return result
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IllegalArgumentException("Spreadsheet exceeds maximum allowed size")
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun parseXml(bytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val root = parseXml(bytes)
        val items = root.getElementsByTagName("si")
        val list = ArrayList<String>(items.length)
        for (i in 0 until items.length) {
            val si = items.item(i) as? Element ?: continue
            val tNodes = si.getElementsByTagName("t")
            val text = buildString {
                for (j in 0 until tNodes.length) {
                    append(tNodes.item(j).textContent.orEmpty())
                }
            }
            list += text
        }
        return list
    }

    private fun resolveSheets(entries: Map<String, ByteArray>): List<Pair<String, String>> {
        val wbBytes = entries["xl/workbook.xml"]
            ?: return entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }.sorted().map { it to it }
        val relTargets = mutableMapOf<String, String>()
        entries["xl/_rels/workbook.xml.rels"]?.let { relBytes ->
            val relRoot = parseXml(relBytes)
            val rels = relRoot.getElementsByTagName("Relationship")
            for (i in 0 until rels.length) {
                val el = rels.item(i) as? Element ?: continue
                val id = el.getAttribute("Id")
                val target = el.getAttribute("Target").trimStart('/')
                if (id.isNotEmpty() && target.isNotEmpty()) {
                    relTargets[id] = if (target.startsWith("xl/")) target else "xl/$target"
                }
            }
        }
        val wbRoot = parseXml(wbBytes)
        val sheets = wbRoot.getElementsByTagName("sheet")
        val resolved = mutableListOf<Pair<String, String>>()
        for (i in 0 until sheets.length) {
            val el = sheets.item(i) as? Element ?: continue
            val name = el.getAttribute("name")
            val rId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                .ifEmpty { el.getAttribute("r:id") }
            val path = relTargets[rId] ?: "xl/worksheets/sheet${i + 1}.xml"
            if (entries.containsKey(path)) resolved += name to path
        }
        return resolved
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val root = parseXml(bytes)
        val rowNodes = root.getElementsByTagName("row")
        val result = mutableListOf<List<String>>()
        for (r in 0 until rowNodes.length) {
            val rowEl = rowNodes.item(r) as? Element ?: continue
            val cells = rowEl.getElementsByTagName("c")
            if (cells.length == 0) continue
            val valuesByCol = sortedMapOf<Int, String>()
            for (c in 0 until cells.length) {
                val cell = cells.item(c) as? Element ?: continue
                val ref = cell.getAttribute("r")
                val colIdx = refToColIndex(ref) ?: c
                val type = cell.getAttribute("t")
                val value = when (type) {
                    "s" -> {
                        val idx = firstChildText(cell, "v")?.trim()?.toIntOrNull()
                        if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                    }
                    "inlineStr" -> {
                        val isEl = firstChildElement(cell, "is")
                        val tList = isEl?.getElementsByTagName("t")
                        if (tList != null) buildString {
                            for (k in 0 until tList.length) append(tList.item(k).textContent.orEmpty())
                        } else ""
                    }
                    else -> firstChildText(cell, "v") ?: ""
                }
                valuesByCol[colIdx] = value.trim()
            }
            if (valuesByCol.isNotEmpty()) {
                val maxCol = valuesByCol.lastKey()
                val rowList = MutableList(maxCol + 1) { col -> valuesByCol[col].orEmpty() }
                if (rowList.any { it.isNotBlank() }) result += rowList
            }
        }
        return result
    }

    private fun firstChildElement(parent: Element, localName: String): Element? {
        val list = parent.getElementsByTagName(localName)
        return if (list.length > 0) list.item(0) as? Element else null
    }

    private fun firstChildText(parent: Element, localName: String): String? =
        firstChildElement(parent, localName)?.textContent

    private fun refToColIndex(ref: String): Int? {
        val letters = ref.takeWhile { it.isLetter() }.uppercase(Locale.US)
        if (letters.isEmpty()) return null
        var acc = 0
        for (ch in letters) {
            acc = acc * 26 + (ch.code - 'A'.code + 1)
        }
        return acc - 1
    }

    // ========================================================================= Field parsers

    private fun parseMoney(raw: String?): Money? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.replace("₹", "").replace(",", "").trim()
        return Money.parseRupees(cleaned).getOrNull()
    }

    private fun parseDecimal(raw: String?): BigDecimal? {
        if (raw.isNullOrBlank()) return null
        return raw.replace("%", "").replace(",", "").trim().toBigDecimalOrNull()
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        // Excel numeric serial date (e.g. 46374)
        s.toDoubleOrNull()?.toLong()?.let { serial ->
            if (serial in 20_000L..90_000L && s.all { it.isDigit() || it == '.' }) {
                return LocalDate.of(1899, 12, 30).plusDays(serial)
            }
        }
        for (fmt in DATE_FORMATS) {
            runCatching { return LocalDate.parse(s, fmt) }
        }
        return null
    }

    private fun parseBoolean(raw: String?): Boolean {
        val norm = raw?.trim()?.lowercase(Locale.US) ?: return false
        return norm == "true" || norm == "yes" || norm == "1"
    }

    private fun parseDayCount(raw: String?): DayCountConvention? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().uppercase(Locale.US)) {
            "30/360" -> DayCountConvention.THIRTY_360
            "ACTUAL/365" -> DayCountConvention.ACTUAL_365
            "ACTUAL/360" -> DayCountConvention.ACTUAL_360
            "ACTUAL/ACTUAL" -> DayCountConvention.ACTUAL_ACTUAL
            else -> parseEnum(raw)
        }
    }

    private inline fun <reified E : Enum<E>> parseEnum(raw: String?): E? {
        if (raw.isNullOrBlank()) return null
        val norm = raw.trim().uppercase(Locale.US).replace(' ', '_').replace('-', '_')
        return enumValues<E>().firstOrNull { it.name == norm }
    }

    companion object {
        private const val MAX_ENTRY_BYTES = 10 * 1024 * 1024
        private const val MAX_WORKBOOK_BYTES = 25 * 1024 * 1024
        private val LOAN_DATE_PREFIX = Regex("^\\[loan:(\\d{4}-\\d{2}-\\d{2})]\\s*(.*)$")
        private val DATE_FORMATS = listOf(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH),
        )
        private val XLSX_BORROWER_HEADERS = listOf(
            "Borrower Name", "Phone", "Email", "Address", "Archived", "Notes",
        )
        private val XLSX_LOAN_HEADERS = listOf(
            "Borrower Name", "Phone", "Principal (INR)", "Lending Date", "Loan Type", "Maturity Date",
            "Interest Type", "Interest Rate (%)", "Rate Period", "Custom Period Days", "Day Count Basis",
            "Compounding", "Repayment Allocation", "Overdue Rate Enabled", "Overdue Rate (%)",
            "Status", "Outstanding Balance (INR)", "Notes",
        )
        private val XLSX_REPAYMENT_HEADERS = listOf(
            "Borrower Name", "Loan Lending Date", "Loan Principal (INR)", "Payment Date",
            "Amount Paid (INR)", "Payment Method", "Reference", "Reversed", "Notes",
        )
        private val CSV_HEADERS = listOf(
            "Record Type", "Borrower Name", "Phone", "Email", "Address", "Archived",
            "Amount (INR)", "Date", "Loan Type", "Maturity Date", "Interest Type",
            "Interest Rate (%)", "Rate Period", "Custom Period Days", "Day Count Basis",
            "Compounding", "Repayment Allocation", "Overdue Rate Enabled", "Overdue Rate (%)",
            "Payment Method", "Reference", "Reversed", "Status", "Outstanding or Loan Principal (INR)", "Notes",
        )
    }
}
