package com.bachatgat.service;

import com.bachatgat.dto.ReportShareRequest;
import com.bachatgat.model.Group;
import com.bachatgat.repository.FirestoreDataService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReportEmailAttachmentTest {
    @Test
    @SuppressWarnings("unchecked")
    void financialSummaryStillOpensAfterEmailEncoding() throws Exception {
        String groupId = "example-group";
        var group = new Group();
        group.setGroupName("Example Bachat Gat");
        var data = mock(FirestoreDataService.class);
        when(data.findGroupById(groupId)).thenReturn(Optional.of(group));
        var mail = mock(JavaMailSender.class);
        ObjectProvider<JavaMailSender> mailProvider = mock(ObjectProvider.class);
        when(mailProvider.getIfAvailable()).thenReturn(mail);
        var session = Session.getInstance(new Properties());
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(session));

        var reports = spy(new ReportService(data, mock(GroupFundService.class), mailProvider,
                new ObjectMapper(), mock(CollectionService.class)));
        doReturn(Map.of("group", group, "totalSavings", new BigDecimal("9459217.25")))
                .when(reports).getGroupFinancialSummary(groupId);
        ReflectionTestUtils.setField(reports, "smtpHost", "smtp.example.test");
        ReflectionTestUtils.setField(reports, "smtpUsername", "reports@example.test");
        ReflectionTestUtils.setField(reports, "smtpPassword", "test-only");
        ReflectionTestUtils.setField(reports, "reportEmailFrom", "reports@example.test");

        var request = new ReportShareRequest();
        request.setChannel("EMAIL");
        request.setReportType("FINANCIAL_SUMMARY");
        request.setRecipient("recipient@example.test");
        var result = reports.sendReportEmail(groupId, request, "test-admin");

        var captured = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(captured.capture());
        var serialized = new ByteArrayOutputStream();
        captured.getValue().writeTo(serialized);
        var received = new MimeMessage(session, new ByteArrayInputStream(serialized.toByteArray()));
        var multipart = (Multipart) received.getContent();
        var attachment = multipart.getBodyPart(1);
        assertEquals(result.get("attachment"), attachment.getFileName());
        assertTrue(attachment.isMimeType("application/pdf"));
        byte[] pdf;
        try (var content = attachment.getInputStream()) {
            pdf = content.readAllBytes();
        }

        var reader = new PdfReader(pdf);
        try {
            assertEquals(1, reader.getNumberOfPages());
            String page = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(page.contains("FINANCIAL_SUMMARY"));
            assertTrue(page.contains("Example Bachat Gat"));
            assertTrue(page.contains("totalSavings: 9459217.25"));
        } finally {
            reader.close();
        }
        String samplePath = System.getProperty("adminReport.samplePath");
        if (samplePath != null) {
            Files.write(Path.of(samplePath), pdf);
        }
    }
}
