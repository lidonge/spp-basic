package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ReplyPresentationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void localePatternsRenderFactsWithoutChangingParticipants() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path resource = root.resolve("META-INF/spp/domains/bank/constants.properties");
        Files.createDirectories(resource.getParent());
        var catalog = new Properties();
        catalog.load(new java.io.StringReader("""
                domain=bank
                defaultLocale=en-US
                supportedLocales=en-US,zh-CN
                default.RECEIPT={amount} on {day}
                locale.zh-CN.RECEIPT={day}：{amount}
                presentation.zh-CN.number=#,##0.00
                presentation.zh-CN.date=yyyyMMdd
                reply.issue.0.target=receipt.text
                reply.issue.0.key=RECEIPT
                reply.issue.0.arg.amount.path=receipt.amount
                reply.issue.0.arg.day.path=receipt.day
                reply.issue.0.arg.day.type=date
                """));
        try (var output = Files.newOutputStream(resource)) { catalog.store(output, null); }

        var facts = new ObjectMapper().createObjectNode();
        facts.putObject("receipt").put("amount", new BigDecimal("1234.50")).put("day", "2026-12-02");
        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, null)) {
            Class<?> request = Proxy.newProxyInstance(loader, new Class<?>[]{Runnable.class}, (proxy, method, args) -> null)
                    .getClass();
            var english = ReplyPresentation.apply(request, "bank.issue", "fr-FR", facts);
            var chinese = ReplyPresentation.apply(request, "bank.issue", "en-US;q=0.2, zh-CN;q=0.8", facts);
            assertEquals("1234.50 on 2026-12-02", english.at("/receipt/text").asText());
            assertEquals("20261202：1,234.50", chinese.at("/receipt/text").asText());
            assertEquals(new BigDecimal("1234.50"), facts.at("/receipt/amount").decimalValue());
            assertTrue(facts.at("/receipt/text").isMissingNode());
        }
    }
}
