package com.bachatgat.service;

import com.bachatgat.exception.ForbiddenException;
import com.bachatgat.model.*;
import com.bachatgat.repository.FirestoreDataService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MemberReportSharingTest {
    private static final String GROUP = "demo-report-group";
    private static final String MEMBER = "DEMO-01";
    private static final YearMonth PERIOD = YearMonth.of(2026, 11);
    private final ObjectMapper mapper = new ObjectMapper();
    private final FirestoreDataService data = mock(FirestoreDataService.class);
    private final ReportService reports = spy(new ReportService(data, mock(GroupFundService.class),
            emptyMailProvider(), mapper, mock(CollectionService.class)));
    private final Member member = new Member();

    @BeforeEach
    void setUp() {
        member.setMemberId(MEMBER);
        member.setStatus(MemberStatus.ACTIVE);
        member.setMobileNumber("9000000001");
        member.setFullName("Example Member");
        Group group = new Group();
        group.setGroupName("Example Bachat Gat");
        Loan loan = new Loan();
        loan.setLoanId("LN-EXAMPLE");
        loan.setMemberName(member.getFullName());
        var rows = IntStream.rangeClosed(1, 75).mapToObj(number -> {
            LoanRepaymentSchedule row = new LoanRepaymentSchedule();
            row.setInstallmentNo(number);
            row.setDueDate(PERIOD.atDay(10).plusMonths(number - 1L));
            row.setTotalDue(BigDecimal.valueOf(1234));
            return row;
        }).toList();
        var txn = new Transaction();
        txn.setType(TransactionType.MEMBER_INCOME_DISTRIBUTION);
        txn.setReference("REFERENCE-FINAL-TRANSACTION");
        txn.setDescription("Example distribution");
        var details = Map.of("member", member, "loanReports", List.of(Map.of("loan", loan, "schedule", rows)),
                "transactions", List.of(txn));
        when(data.getMemberForLending(MEMBER, GROUP)).thenReturn(member);
        doReturn(Map.of("group", group, "totalExpected", BigDecimal.valueOf(5000),
                "memberReports", List.of(details), "loans", List.of(loan)))
                .when(reports).getMonthlyReport(GROUP, PERIOD.getMonthValue(), PERIOD.getYear());
    }

    @Test
    void wholePdfContainsAllSectionsAndItemsAcrossPages() throws Exception {
        byte[] pdf = reports.memberMonthlyReportPdf(MEMBER, GROUP, PERIOD);
        PdfReader reader = new PdfReader(pdf);
        try {
            assertTrue(reader.getNumberOfPages() >= 3);
            StringBuilder contents = new StringBuilder();
            var extractor = new PdfTextExtractor(reader);
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                contents.append(extractor.getTextFromPage(page)).append('\n');
            }
            for (String label : List.of("November 2026", "Summary", "Group balance sheet", "Monthly loan instalments",
                    "Other income and expenses", "Monthly collections", "Member savings and loan position",
                    "LN-EXAMPLE", "2033-01-10", "REFERENCE-FINAL-TRANSACTION")) {
                assertTrue(contents.toString().replaceAll("\\s+", "").contains(label.replace(" ", "")), () -> "PDF missing " + label);
            }
            assertFalse(contents.toString().contains(member.getMobileNumber()), "Report should not include contact details.");
        } finally {
            reader.close();
        }
        String samplePath = System.getProperty("memberReport.samplePath");
        if (samplePath != null) Files.write(Path.of(samplePath), pdf);
    }

    @Test
    void reportsCanBeDownloadedWhenWhatsAppDeliveryIsUnavailable() {
        assertEquals("SHARE_MANUALLY", reports.shareMemberMonthlyReport(MEMBER, GROUP, PERIOD).get("status"));
        configureWhatsApp();
        assertEquals("SHARE_MANUALLY", reports.shareMemberMonthlyReport(MEMBER, GROUP, PERIOD).get("status"));
        verify(reports, never()).uploadWhatsAppDocument(any(), anyString());
    }

    @Test
    void activeMemberUsesRegisteredNumberAndUploadedPdfAsTemplateAttachment() throws Exception {
        configureWhatsApp();
        ReflectionTestUtils.setField(reports, "whatsappMemberTemplate", "member_monthly_report");
        ReflectionTestUtils.setField(reports, "whatsappMemberTemplateLanguage", "en_US");
        doAnswer(call -> {
            byte[] pdf = call.getArgument(0);
            var reader = new PdfReader(pdf);
            try {
                assertTrue(reader.getNumberOfPages() >= 3);
            } finally {
                reader.close();
            }
            assertEquals("bachat-gat-monthly-report-2026-11.pdf", call.getArgument(1));
            return "demo-media-id";
        }).when(reports).uploadWhatsAppDocument(any(), anyString());
        doAnswer(call -> {
            var message = mapper.readTree((String) call.getArgument(1));
            assertEquals("919000000001", message.path("to").asText());
            assertEquals("template", message.path("type").asText());
            var header = message.path("template").path("components").path(0);
            assertEquals("header", header.path("type").asText());
            assertEquals("demo-media-id", header.path("parameters").path(0).path("document").path("id").asText());
            return acceptedResponse();
        }).when(reports).sendWhatsAppRequest(eq("messages"), anyString());

        assertEquals("ACCEPTED", reports.shareMemberMonthlyReport(MEMBER, GROUP, PERIOD).get("status"));
    }

    @Test
    void inactiveMemberCannotExportOrSendThePdf() {
        member.setStatus(MemberStatus.SUSPENDED);
        assertThrows(ForbiddenException.class, () -> reports.memberMonthlyReportPdf(MEMBER, GROUP, PERIOD));
        assertThrows(ForbiddenException.class, () -> reports.shareMemberMonthlyReport(MEMBER, GROUP, PERIOD));
        verify(reports, never()).sendWhatsAppRequest(anyString(), anyString());
    }

    private void configureWhatsApp() {
        ReflectionTestUtils.setField(reports, "whatsappReportsEnabled", true);
        ReflectionTestUtils.setField(reports, "whatsappPhoneNumberId", "demo-id");
        ReflectionTestUtils.setField(reports, "whatsappAccessToken", "demo-token");
        ReflectionTestUtils.setField(reports, "whatsappDefaultCountryCode", "91");
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> acceptedResponse() {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"messages\":[{\"id\":\"wamid.demo\"}]}");
        return response;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<JavaMailSender> emptyMailProvider() { return mock(ObjectProvider.class); }
}
