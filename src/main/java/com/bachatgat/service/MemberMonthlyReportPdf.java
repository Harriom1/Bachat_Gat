package com.bachatgat.service;

import com.bachatgat.model.CollectionRecord;
import com.bachatgat.model.Group;
import com.bachatgat.model.GroupMasterData;
import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.Member;
import com.bachatgat.model.Transaction;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

final class MemberMonthlyReportPdf {
    private static final Color INK = new Color(23, 41, 66);
    private static final Color BLUE = new Color(11, 73, 122);
    private static final Color STRIPE = new Color(241, 246, 251);
    private static final Font TITLE = new Font(Font.HELVETICA, 24, Font.BOLD, INK);
    private static final Font HEADING = new Font(Font.HELVETICA, 13, Font.BOLD, BLUE);
    private static final Font BODY = new Font(Font.HELVETICA, 9, Font.NORMAL, INK);
    private static final Font HEADER = new Font(Font.HELVETICA, 8, Font.BOLD, Color.WHITE);
    private final Document document = new Document(PageSize.A4.rotate(), 40, 40, 40, 48);

    byte[] render(Map<String, Object> report, YearMonth period) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            PdfWriter writer = PdfWriter.getInstance(document, output);
            writer.setPageEvent(new PdfPageEventHelper() {
                @Override
                public void onEndPage(PdfWriter writer, Document page) {
                    var footer = new PdfPTable(2);
                    footer.setTotalWidth(page.right() - page.left());
                    footer.addCell(footerCell("Bachat Gat Monthly Report", Element.ALIGN_LEFT));
                    footer.addCell(footerCell("Page " + writer.getPageNumber(), Element.ALIGN_RIGHT));
                    footer.writeSelectedRows(0, -1, page.left(), 34, writer.getDirectContent());
                }
            });
            document.addTitle("Bachat Gat Monthly Report");
            document.open();
            document.add(new Paragraph("Bachat Gat Monthly Report", TITLE));
            Group group = (Group) report.get("group");
            document.add(new Paragraph(group.getGroupName() + "  |  "
                    + period.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)), BODY));
            summary(report);
            balances(map(report.get("groupBalanceSheet")));
            activity(report);
            members(report);
            if (report.get("rules") instanceof GroupMasterData rules) {
                table("Group rules", "Rule|Value", rows(
                        row("Monthly Bachat", money(rules.getMonthlyBachatAmount())),
                        row("Collection due day", text(rules.getCollectionDueDay())),
                        row("Late payment fee", money(rules.getLatePaymentFee())),
                        row("Monthly loan interest rate", percent(com.bachatgat.util.FinancialCalculator.monthlyRate(rules.getMonthlyLoanInterestRate(), rules.getLoanInterestRate()))),
                        row("Member loan limit", money(rules.getMaxLoanAmountPerMember()))));
            }
        } catch (DocumentException ex) {
            throw new IllegalStateException("Could not generate the monthly report PDF.", ex);
        } finally {
            if (document.isOpen()) document.close();
        }
        return output.toByteArray();
    }

    private void summary(Map<String, Object> report) throws DocumentException {
        financialTable("Summary", report, Map.ofEntries(
                Map.entry("Expected Monthly Bachat", "totalExpected"),
                Map.entry("Monthly Bachat Collected", "totalCollected"),
                Map.entry("Monthly Bachat Pending", "totalPending"),
                Map.entry("Monthly Bachat Penalty", "totalMonthlyBachatPenalty"),
                Map.entry("Opening Fund", "openingFund"),
                Map.entry("Remaining Fund", "remainingFund"),
                Map.entry("Loan Principal Recovered", "loanPrincipalRecovered"),
                Map.entry("Loan Interest Income", "loanInterestIncome"),
                Map.entry("Loan Disbursement", "loanDisbursement"),
                Map.entry("Monthly Expenses", "monthlyExpenses")),
                List.of("Expected Monthly Bachat", "Monthly Bachat Collected", "Monthly Bachat Pending",
                        "Monthly Bachat Penalty", "Opening Fund", "Remaining Fund", "Loan Principal Recovered",
                        "Loan Interest Income", "Loan Disbursement", "Monthly Expenses"));
    }

    private void balances(Map<?, ?> balance) throws DocumentException {
        table("Group balance sheet", "Item|Amount", rows(
                row("Previous Balance", money(balance.get("previousBalance"))),
                row("Savings Collected", money(balance.get("savingsCollected"))),
                row("Interest Collected", money(balance.get("interestCollected"))),
                row("Loan Instalments", money(balance.get("loanInstallmentsCollected"))),
                row("Penalties Collected", money(balance.get("penaltyCollected"))),
                row("Other Income", money(balance.get("otherIncome"))),
                row("Other Expenses", money(balance.get("otherExpenses"))),
                row("Loans Disbursed", money(balance.get("loansDisbursed"))),
                row("Closing Balance", money(balance.get("closingBalance")))));
    }

    private void activity(Map<String, Object> report) throws DocumentException {
        table("Monthly loan instalments", "Member|Instalment|Interest|Penalty|Balance",
                entries(report, "monthlyLoanInstallments").map(item -> {
                    var row = map(item);
                    return row(text(row.get("memberName")), money(row.get("installment")), money(row.get("interest")),
                            money(row.get("penalty")), money(row.get("loanBalance")));
                }));
        table("Other income and expenses", "Type|Description|Amount", Stream.concat(
                entries(report, "otherIncomeRows").map(item -> incomeExpense("Income", map(item))),
                entries(report, "otherExpenseRows").map(item -> incomeExpense("Expense", map(item)))));
        table("Member income and expense entries", "Member|Date|Type|Description|Amount",
                entries(report, "memberReports").map(MemberMonthlyReportPdf::map).flatMap(item -> {
                    Member member = (Member) item.get("member");
                    return entries(item, "transactions").map(Transaction.class::cast)
                            .filter(MemberMonthlyReportPdf::isIncomeOrExpense)
                            .map(txn -> row(text(member.getFullName()), text(txn.getDate()), text(txn.getType()).replace('_', ' '),
                                    text(txn.getDescription()), money(txn.getAmount())));
                }));
        table("Monthly collections", "Member|Monthly Bachat|Status", Stream.concat(
                entries(report, "paidMonthlyBachat"), entries(report, "unpaidMonthlyBachat")).map(item -> {
                    var row = map(item);
                    return row(text(row.get("memberName")), money(row.get("monthlyBachat")), text(row.get("status")));
                }));
    }

    private String installmentStatus(Loan loan) {
        if (loan.getInstallmentStatus() != null) {
            return loan.getInstallmentStatus() == com.bachatgat.model.RepaymentStatus.PARTIAL
                    ? "Partially paid" : text(loan.getInstallmentStatus());
        }
        return loan.getStatus() == com.bachatgat.model.LoanStatus.PARTIALLY_PAID ? "ACTIVE" : text(loan.getStatus());
    }

    private void members(Map<String, Object> report) throws DocumentException {
        table("Member savings and loan position", "Member|Monthly Bachat|Savings|Outstanding",
                entries(report, "memberLoanLedger").map(item -> {
                    var row = map(item);
                    return row(text(row.get("memberName")), money(row.get("monthlyBachat")),
                            money(row.get("totalSavings")), money(row.get("loanOutstanding")));
                }));
        table("All loans", "Loan ID|Borrower|Remaining Principal|EMI|Monthly Rate|Outstanding|EMI Status",
                entries(report, "loans").map(Loan.class::cast).map(loan ->
                        row(text(loan.getLoanId()), text(loan.getMemberName()), money(loan.getOutstandingPrincipal()),
                                money(loan.getMonthlyInstallment()), percent("MONTHLY".equalsIgnoreCase(loan.getInterestRateBasis()) ? loan.getInterestRate()
                                        : com.bachatgat.util.FinancialCalculator.monthlyRate(null, loan.getInterestRate())),
                                money(loan.getTotalOutstanding()), installmentStatus(loan))));
        for (Object item : entries(report, "memberReports").toList()) {
            var memberReport = map(item);
            Member member = (Member) memberReport.get("member");
            table(text(member.getFullName()) + " (" + text(member.getMemberId()) + ")",
                    "Status|Monthly Bachat|Total Savings|Loan Outstanding", rows(
                            row(text(member.getStatus()), money(memberReport.get("monthlyBachat")),
                                    money(memberReport.get("totalSavings")), money(memberReport.get("loanOutstanding")))));
            table("Collection history", "Period|Expected|Paid|Pending|Status|Payment Date",
                    entries(memberReport, "collections").map(CollectionRecord.class::cast).map(collection ->
                            row(collection.getMonth() + "/" + collection.getYear(), money(collection.getExpectedAmount()),
                                    money(collection.getPaidAmount()), money(collection.getPendingAmount()),
                                    text(collection.getStatus()), text(collection.getPaymentDate()))));
            for (Object loanReport : entries(memberReport, "loanReports").toList()) {
                var details = map(loanReport);
                Loan loan = (Loan) details.get("loan");
                table("Loan " + text(loan.getLoanId()) + " - " + installmentStatus(loan),
                        "Remaining Principal|EMI|Interest Paid|Outstanding", rows(row(money(loan.getOutstandingPrincipal()),
                                money(loan.getMonthlyInstallment()), money(loan.getInterestPaid()), money(loan.getTotalOutstanding()))));
                table("Repayment schedule", "No.|Due Date|Opening Principal|Principal|Interest|EMI Due|Paid|Closing Principal|Status",
                        entries(details, "schedule").map(LoanRepaymentSchedule.class::cast).map(s ->
                                row(text(s.getInstallmentNo()), text(s.getDueDate()), money(s.getOpeningPrincipal()),
                                        money(s.getPrincipalAmount()), money(s.getInterestAmount()), money(s.getTotalDue()),
                                        money(s.getPaidAmount()), money(s.getClosingPrincipal()), text(s.getStatus()))));
            }
            table("Transactions", "Date|Type|Amount|Status|Reference",
                    entries(memberReport, "transactions").map(Transaction.class::cast).map(txn ->
                            row(text(txn.getDate()), text(txn.getType()).replace('_', ' '), money(txn.getAmount()),
                                    text(txn.getPaymentStatus()), text(txn.getReference()))));
        }
    }

    private void financialTable(String title, Map<String, Object> report, Map<String, String> keys, List<String> labels)
            throws DocumentException {
        table(title, "Financial item|Amount", labels.stream().map(label -> row(label, money(report.get(keys.get(label))))));
    }

    private void table(String title, String headings, Stream<List<String>> entries) throws DocumentException {
        String[] columns = headings.split("\\|");
        PdfPTable table = new PdfPTable(columns.length);
        table.setWidthPercentage(100);
        table.setSpacingBefore(11);
        PdfPCell banner = cell(title, HEADING, STRIPE);
        banner.setColspan(columns.length);
        banner.setPadding(8);
        table.addCell(banner);
        for (String column : columns) table.addCell(cell(column, HEADER, BLUE));
        table.setHeaderRows(2);
        var items = entries.iterator();
        if (!items.hasNext()) {
            PdfPCell empty = cell("No records", BODY, Color.WHITE);
            empty.setColspan(columns.length);
            table.addCell(empty);
        }
        int index = 0;
        while (items.hasNext()) {
            Color color = index++ % 2 == 0 ? Color.WHITE : STRIPE;
            for (String value : items.next()) table.addCell(cell(value, BODY, color));
        }
        document.add(table);
    }

    private static PdfPCell cell(String value, Font font, Color color) {
        PdfPCell cell = new PdfPCell(new Phrase(value, font));
        cell.setPadding(5);
        cell.setBorderColor(new Color(220, 229, 237));
        cell.setBackgroundColor(color);
        return cell;
    }

    private static PdfPCell footerCell(String value, int align) {
        PdfPCell cell = cell(value, BODY, Color.WHITE);
        cell.setBorder(PdfPCell.TOP);
        cell.setHorizontalAlignment(align);
        return cell;
    }

    private static List<String> incomeExpense(String type, Map<?, ?> item) {
        return row(type, text(item.get("description")), money(item.get("amount")));
    }

    private static boolean isIncomeOrExpense(Transaction transaction) {
        if (transaction.getType() == null) return false;
        String type = transaction.getType().name();
        return type.contains("INCOME") || type.contains("EXPENSE") || type.contains("DISTRIBUTION");
    }

    private static Stream<?> entries(Map<?, ?> parent, String key) {
        return parent.get(key) instanceof List<?> list ? list.stream() : Stream.empty();
    }

    private static Map<?, ?> map(Object value) { return value instanceof Map<?, ?> map ? map : Map.of(); }
    private static List<String> row(String... values) { return List.of(values); }
    @SafeVarargs private static Stream<List<String>> rows(List<String>... values) { return Stream.of(values); }
    private static String text(Object value) { return value == null || value.toString().isBlank() ? "-" : value.toString(); }
    private static String percent(Object value) { return value == null ? "-" : value + "%"; }
    private static String money(Object value) {
        return String.format(Locale.ENGLISH, "INR %,.2f", value instanceof BigDecimal amount ? amount : BigDecimal.ZERO);
    }
}
