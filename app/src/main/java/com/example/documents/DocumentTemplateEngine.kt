package com.example.documents

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.round

enum class DocumentTemplateType(val label: String, val defaultExtension: String, val description: String) {
    INVOICE("Invoice", "pdf", "Itemized tax invoice with real line totals"),
    EMI_SCHEDULE("EMI Schedule", "xlsx", "Loan amortization table with exact EMI, interest, principal & balance"),
    MONTHLY_REPORT("Monthly Report", "pdf", "Executive monthly KPI & variance report"),
    BUSINESS_REPORT("Business Report", "docx", "Structured business report with headings and tables"),
    ATTENDANCE_SHEET("Attendance Sheet", "xlsx", "Team attendance tracker with formula-calculated totals"),
    CUSTOMER_RECORDS("Customer Records", "xlsx", "Structured CRM ledger with status and balance totals"),
    FINANCIAL_SUMMARY("Financial Summary", "pdf", "Income, expenses, net margin, and category breakdown"),
    PRESENTATION("Presentation", "pptx", "Multi-slide themed presentation deck"),
    PROFESSIONAL_LETTER("Professional Letter", "docx", "Formal business letter with recipient, subject, and sign-off")
}

data class EmiRow(
    val month: Int,
    val emi: Double,
    val principalPaid: Double,
    val interestPaid: Double,
    val remainingBalance: Double
)

/**
 * Deterministic document-template engine independent of LLM parameter size.
 * Even a 270M/0.6B/1B model (or one-tap UI actions) can invoke these templates
 * using real amortization/invoice/financial calculations rather than fabricated numbers.
 */
class DocumentTemplateEngine(
    private val workspace: WorkspaceFileManager,
    private val excelEngine: ExcelDocumentEngine,
    private val pdfEngine: PdfDocumentEngine,
    private val wordEngine: WordDocumentEngine,
    private val pptEngine: PowerPointDocumentEngine
) {
    private fun todayDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun computeEmiSchedule(
        principal: Double,
        annualInterestRatePercent: Double,
        tenureMonths: Int
    ): List<EmiRow> {
        require(principal > 0.0 && tenureMonths > 0) { "Principal and tenure must be positive." }
        val monthlyRate = (annualInterestRatePercent / 100.0) / 12.0
        val emi = if (monthlyRate == 0.0) {
            principal / tenureMonths
        } else {
            val factor = (1.0 + monthlyRate).pow(tenureMonths)
            (principal * monthlyRate * factor) / (factor - 1.0)
        }
        var balance = principal
        val rows = mutableListOf<EmiRow>()
        for (m in 1..tenureMonths) {
            val interest = balance * monthlyRate
            val principalPart = (emi - interest).coerceAtMost(balance)
            balance = (balance - principalPart).coerceAtLeast(0.0)
            rows += EmiRow(
                month = m,
                emi = round2(emi),
                principalPaid = round2(principalPart),
                interestPaid = round2(interest),
                remainingBalance = round2(balance)
            )
        }
        return rows
    }

    fun generateFromTemplate(
        template: DocumentTemplateType,
        fileName: String? = null,
        params: Map<String, String> = emptyMap()
    ): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseName = fileName?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                WorkspaceDownloadHelper.ensureOutputExtension(raw, template.defaultExtension)
                    .removePrefix("documents/")
            }
            ?: "${template.name.lowercase()}_$ts.${template.defaultExtension}"
        val target = workspace.resolveSafe("documents/$baseName")

        return when (template) {
            DocumentTemplateType.EMI_SCHEDULE -> {
                val principal = params["principal"]?.toDoubleOrNull() ?: 500_000.0
                val rate = params["annualRate"]?.toDoubleOrNull() ?: 9.5
                val months = params["months"]?.toIntOrNull() ?: 12
                val schedule = computeEmiSchedule(principal, rate, months)
                val rows = mutableListOf(
                    mutableListOf(
                        SpreadsheetCell("Month", isHeader = true),
                        SpreadsheetCell("EMI", isHeader = true),
                        SpreadsheetCell("Principal", isHeader = true),
                        SpreadsheetCell("Interest", isHeader = true),
                        SpreadsheetCell("Balance", isHeader = true)
                    )
                )
                schedule.forEach { r ->
                    rows += mutableListOf(
                        SpreadsheetCell(r.month.toString(), isCurrencyOrNumeric = true),
                        SpreadsheetCell(r.emi.toString(), isCurrencyOrNumeric = true),
                        SpreadsheetCell(r.principalPaid.toString(), isCurrencyOrNumeric = true),
                        SpreadsheetCell(r.interestPaid.toString(), isCurrencyOrNumeric = true),
                        SpreadsheetCell(r.remainingBalance.toString(), isCurrencyOrNumeric = true)
                    )
                }
                val lastDataRow = schedule.size + 1
                rows += mutableListOf(
                    SpreadsheetCell("TOTAL", isHeader = true),
                    SpreadsheetCell("0", formula = "=SUM(B2:B$lastDataRow)", isCurrencyOrNumeric = true),
                    SpreadsheetCell("0", formula = "=SUM(C2:C$lastDataRow)", isCurrencyOrNumeric = true),
                    SpreadsheetCell("0", formula = "=SUM(D2:D$lastDataRow)", isCurrencyOrNumeric = true),
                    SpreadsheetCell(schedule.lastOrNull()?.remainingBalance?.toString() ?: "0", isCurrencyOrNumeric = true)
                )
                val summarySheet = SpreadsheetSheet(
                    "Loan Summary",
                    mutableListOf(
                        mutableListOf(SpreadsheetCell("Parameter", isHeader = true), SpreadsheetCell("Value", isHeader = true)),
                        mutableListOf(SpreadsheetCell("Principal"), SpreadsheetCell(round2(principal).toString())),
                        mutableListOf(SpreadsheetCell("Annual Interest (%)"), SpreadsheetCell(rate.toString())),
                        mutableListOf(SpreadsheetCell("Tenure (Months)"), SpreadsheetCell(months.toString())),
                        mutableListOf(SpreadsheetCell("Monthly EMI"), SpreadsheetCell(schedule.firstOrNull()?.emi?.toString() ?: "0")),
                        mutableListOf(SpreadsheetCell("Total Interest"), SpreadsheetCell(round2(schedule.sumOf { it.interestPaid }).toString())),
                        mutableListOf(SpreadsheetCell("Total Payable"), SpreadsheetCell(round2(schedule.sumOf { it.emi }).toString()))
                    )
                )
                excelEngine.createOrSaveWorkbook(target, listOf(SpreadsheetSheet("EMI Schedule", rows), summarySheet))
            }

            DocumentTemplateType.INVOICE -> {
                val client = params["client"] ?: "Acme Enterprise Ltd."
                val invoiceNo = params["invoiceNo"] ?: "INV-${ts.takeLast(6)}"
                val items = listOf(
                    Triple("On-Device AI Workstation Setup", 1.0, 1200.0),
                    Triple("Document Automation Pipeline", 2.0, 450.0),
                    Triple("Local Tool Automation Support", 5.0, 110.0)
                )
                val subtotal = items.sumOf { it.second * it.third }
                val tax = round2(subtotal * 0.18)
                val grandTotal = round2(subtotal + tax)
                val tableRows = items.map { (desc, qty, unit) ->
                    listOf(desc, qty.toInt().toString(), formatMoney(unit), formatMoney(qty * unit))
                } + listOf(
                    listOf("Subtotal", "", "", formatMoney(subtotal)),
                    listOf("Tax (18%)", "", "", formatMoney(tax)),
                    listOf("TOTAL DUE", "", "", formatMoney(grandTotal))
                )
                pdfEngine.createPdf(
                    targetFile = target,
                    title = "TAX INVOICE #$invoiceNo",
                    subtitle = "Date: ${todayDate()}  |  Billed To: $client",
                    sections = listOf(
                        PdfSection(
                            heading = "Line Items",
                            table = PdfTableBlock(
                                headers = listOf("Description", "Qty", "Unit Price", "Amount"),
                                rows = tableRows
                            )
                        ),
                        PdfSection(
                            heading = "Payment Terms",
                            paragraphs = listOf("Due within 14 days. All totals computed deterministically by LocalMind Document Engine.")
                        )
                    )
                )
            }

            DocumentTemplateType.MONTHLY_REPORT -> {
                val month = params["month"] ?: SimpleDateFormat("MMMM yyyy", Locale.US).format(Date())
                val revenue = params["revenue"]?.toDoubleOrNull() ?: 48500.0
                val expenses = params["expenses"]?.toDoubleOrNull() ?: 31200.0
                val net = round2(revenue - expenses)
                val margin = if (revenue > 0) round2((net / revenue) * 100.0) else 0.0
                pdfEngine.createPdf(
                    targetFile = target,
                    title = "Monthly Operations Report - $month",
                    subtitle = "Generated ${todayDate()} via LocalMind AI",
                    sections = listOf(
                        PdfSection(
                            heading = "Executive Summary",
                            paragraphs = listOf(
                                "Net operating balance for $month stands at ${formatMoney(net)} with an operating margin of $margin%."
                            )
                        ),
                        PdfSection(
                            heading = "Financial Metrics",
                            table = PdfTableBlock(
                                headers = listOf("Metric", "Amount", "Notes"),
                                rows = listOf(
                                    listOf("Gross Revenue", formatMoney(revenue), "Verified local ledger"),
                                    listOf("Operating Expenses", formatMoney(expenses), "Verified local ledger"),
                                    listOf("Net Surplus", formatMoney(net), "Computed (Revenue - Expenses)"),
                                    listOf("Margin (%)", "$margin%", "Net / Revenue")
                                )
                            )
                        )
                    )
                )
            }

            DocumentTemplateType.BUSINESS_REPORT -> {
                val title = params["title"] ?: "Quarterly Business Review"
                val summary = params["summary"] ?: "Comprehensive operational review prepared locally on Android with zero cloud data leakage."
                wordEngine.createDocx(
                    targetFile = target,
                    title = title,
                    blocks = listOf(
                        WordBlock.Paragraph("Date: ${todayDate()}", italic = true, colorHex = "475569"),
                        WordBlock.Heading("1. Executive Overview", 2),
                        WordBlock.Paragraph(summary),
                        WordBlock.Heading("2. Key Operational Deliverables", 2),
                        WordBlock.Table(
                            headers = listOf("Initiative", "Owner", "Status", "Target"),
                            rows = listOf(
                                listOf("Offline Inference Rollout", "AI Ops", "Active", "100% Local"),
                                listOf("Document Automation", "Platform", "Verified", "XLSX/DOCX/PDF"),
                                listOf("Security Compliance", "Security", "Enforced", "On-Device Sandbox")
                            )
                        )
                    )
                )
            }

            DocumentTemplateType.ATTENDANCE_SHEET -> {
                val rows = mutableListOf(
                    mutableListOf(
                        SpreadsheetCell("Employee", isHeader = true),
                        SpreadsheetCell("Mon", isHeader = true),
                        SpreadsheetCell("Tue", isHeader = true),
                        SpreadsheetCell("Wed", isHeader = true),
                        SpreadsheetCell("Thu", isHeader = true),
                        SpreadsheetCell("Fri", isHeader = true),
                        SpreadsheetCell("Days Present", isHeader = true)
                    ),
                    mutableListOf(
                        SpreadsheetCell("A. Sharma"),
                        SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("1"),
                        SpreadsheetCell("0", formula = "=SUM(B2:F2)")
                    ),
                    mutableListOf(
                        SpreadsheetCell("M. Chen"),
                        SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("0"), SpreadsheetCell("1"), SpreadsheetCell("1"),
                        SpreadsheetCell("0", formula = "=SUM(B3:F3)")
                    ),
                    mutableListOf(
                        SpreadsheetCell("R. Patel"),
                        SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("1"), SpreadsheetCell("0"),
                        SpreadsheetCell("0", formula = "=SUM(B4:F4)")
                    ),
                    mutableListOf(
                        SpreadsheetCell("Team Total", isHeader = true),
                        SpreadsheetCell("0", formula = "=SUM(B2:B4)"),
                        SpreadsheetCell("0", formula = "=SUM(C2:C4)"),
                        SpreadsheetCell("0", formula = "=SUM(D2:D4)"),
                        SpreadsheetCell("0", formula = "=SUM(E2:E4)"),
                        SpreadsheetCell("0", formula = "=SUM(F2:F4)"),
                        SpreadsheetCell("0", formula = "=SUM(G2:G4)")
                    )
                )
                excelEngine.createOrSaveWorkbook(target, listOf(SpreadsheetSheet("Attendance", rows)))
            }

            DocumentTemplateType.CUSTOMER_RECORDS -> {
                val rows = mutableListOf(
                    mutableListOf(
                        SpreadsheetCell("Customer ID", isHeader = true),
                        SpreadsheetCell("Name", isHeader = true),
                        SpreadsheetCell("Email", isHeader = true),
                        SpreadsheetCell("Account Tier", isHeader = true),
                        SpreadsheetCell("Balance Due", isHeader = true)
                    ),
                    mutableListOf(SpreadsheetCell("CUST-101"), SpreadsheetCell("Northwind Traders"), SpreadsheetCell("billing@northwind.example"), SpreadsheetCell("Enterprise"), SpreadsheetCell("1450.00")),
                    mutableListOf(SpreadsheetCell("CUST-102"), SpreadsheetCell("Contoso Retail"), SpreadsheetCell("ap@contoso.example"), SpreadsheetCell("Growth"), SpreadsheetCell("620.00")),
                    mutableListOf(SpreadsheetCell("CUST-103"), SpreadsheetCell("Apex Logistics"), SpreadsheetCell("finance@apex.example"), SpreadsheetCell("Enterprise"), SpreadsheetCell("2180.00")),
                    mutableListOf(SpreadsheetCell("TOTAL"), SpreadsheetCell(""), SpreadsheetCell(""), SpreadsheetCell("3 Accounts"), SpreadsheetCell("0", formula = "=SUM(E2:E4)"))
                )
                excelEngine.createOrSaveWorkbook(target, listOf(SpreadsheetSheet("Customers", rows)))
            }

            DocumentTemplateType.FINANCIAL_SUMMARY -> {
                val income = params["income"]?.toDoubleOrNull() ?: 92000.0
                val payroll = params["payroll"]?.toDoubleOrNull() ?: 41000.0
                val infra = params["infra"]?.toDoubleOrNull() ?: 8400.0
                val ops = params["ops"]?.toDoubleOrNull() ?: 11200.0
                val totalExp = round2(payroll + infra + ops)
                val net = round2(income - totalExp)
                pdfEngine.createPdf(
                    targetFile = target,
                    title = "Financial Summary Statement",
                    subtitle = "Period Ending ${todayDate()}",
                    sections = listOf(
                        PdfSection(
                            heading = "Income & Expense Ledger",
                            table = PdfTableBlock(
                                headers = listOf("Category", "Type", "Amount"),
                                rows = listOf(
                                    listOf("Operating Revenue", "Credit", formatMoney(income)),
                                    listOf("Payroll & Benefits", "Debit", formatMoney(payroll)),
                                    listOf("Infrastructure", "Debit", formatMoney(infra)),
                                    listOf("Operations", "Debit", formatMoney(ops)),
                                    listOf("Total Expenses", "Subtotal", formatMoney(totalExp)),
                                    listOf("Net Profit", "Summary", formatMoney(net))
                                )
                            )
                        )
                    )
                )
            }

            DocumentTemplateType.PRESENTATION -> {
                val deckTitle = params["title"] ?: "LocalMind AI Workstation Overview"
                pptEngine.createPptx(
                    targetFile = target,
                    slides = listOf(
                        PresentationSlide(
                            title = deckTitle,
                            bullets = listOf(
                                "100% Offline LLM Inference via LiteRT-LM",
                                "Hardware-Aware Memory Compatibility Guardrails",
                                "On-Device Inference & Roleplay Studio"
                            )
                        ),
                        PresentationSlide(
                            title = "Deterministic Document Pipelines",
                            bullets = listOf(
                                "Native XLSX spreadsheets with validated formulas",
                                "Structured DOCX reports & PPTX decks",
                                "Multi-page PDF generation, extraction & merging"
                            ),
                            table = SlideTable(
                                headers = listOf("Format", "Engine", "Status"),
                                rows = listOf(
                                    listOf("XLSX / CSV", "OOXML Engine", "Ready"),
                                    listOf("PDF", "PdfDocument + PDFBox", "Ready"),
                                    listOf("DOCX / PPTX", "OOXML Engine", "Ready")
                                )
                            )
                        )
                    ),
                    theme = PresentationTheme.MIDNIGHT_TECH
                )
            }

            DocumentTemplateType.PROFESSIONAL_LETTER -> {
                val recipient = params["recipient"] ?: "Operations Director"
                val subject = params["subject"] ?: "Project Status and Upcoming Milestones"
                val body = params["body"] ?: "Please find enclosed the updated deliverables generated and verified through our local workstation environment."
                wordEngine.createDocx(
                    targetFile = target,
                    title = "Formal Correspondence",
                    blocks = listOf(
                        WordBlock.Paragraph("Date: ${todayDate()}"),
                        WordBlock.Paragraph("To: $recipient", bold = true),
                        WordBlock.Paragraph("Subject: $subject", bold = true, colorHex = "006B8F"),
                        WordBlock.Paragraph("Dear $recipient,"),
                        WordBlock.Paragraph(body),
                        WordBlock.Paragraph("Sincerely,"),
                        WordBlock.Paragraph("LocalMind AI Workstation User", bold = true)
                    )
                )
            }
        }
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun formatMoney(v: Double): String = String.format(Locale.US, "%.2f", v)
}
