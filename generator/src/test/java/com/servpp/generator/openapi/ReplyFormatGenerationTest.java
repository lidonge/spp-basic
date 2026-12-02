package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.Assert.*;

public class ReplyFormatGenerationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path sources() throws Exception {
        Path source = temporary.newFolder("sources").toPath();
        Files.writeString(source.resolve("bank.spp"), """
                domain bank;
                Enum LoanStatus { ISSUED: "Issued", DECLINED: "Declined" }
                Contract Receipt short receipt { String text; String number; LoanStatus status; }
                atomic calculate populate(Receipt) { receipt.status = LoanStatus.ISSUED; }
                Scenario serial issue(Receipt) { populate; }
                """);
        Files.writeString(source.resolve("bank.app"), """
                domain bank;
                i18n {
                    defaultLocale "en-US";
                    supportedLocales "en-US", "zh-CN";
                    presentation "zh-CN" { number: "#,##0.00"; }
                }
                template LOAN = "Loan {number}: {status}";
                @payload(response="text=receipt.text") {
                    issue;
                    format receipt.text = LOAN(number: receipt.number, status: receipt.status);
                }
                """);
        Files.writeString(source.resolve("bank.phy"), """
                domain bank;
                phy {
                    i18n {
                        resources: "resources";
                        presentation "zh-CN" { date: "yyyyMMdd"; }
                    }
                }
                """);
        Files.createDirectory(source.resolve("resources"));
        return source;
    }

    private Properties generate(Path source) throws Exception {
        Path output = temporary.newFolder().toPath();
        GeneratorUtil.execute(source.toFile(), output.resolve("yaml").toFile(),
                output.resolve("java").toFile(), "com.servpp.reply");
        var catalog = new Properties();
        try (var input = Files.newInputStream(output.resolve("resources/META-INF/spp/constants.properties"))) {
            catalog.load(input);
        }
        return catalog;
    }

    @Test public void templateAndEnumLabelsComeFromDeclarationsAndNonDefaultBundles() throws Exception {
        Path source = sources();
        Files.writeString(source.resolve("resources/zh-CN.properties"), """
                LOAN=贷款 {number}：{status}
                LoanStatus.ISSUED=已发放
                LoanStatus.DECLINED=已拒绝
                """);
        Files.writeString(source.resolve("resources/en-US.properties"), "LOAN=Obsolete {number} {status}\n");
        var findings = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
        Properties catalog;
        try (var diagnostics = com.servpp.lang.lint.CompilerDiagnostics.observe(findings::add)) {
            catalog = generate(source);
        }
        assertTrue(findings.stream().anyMatch(diagnostic -> diagnostic.code().equals("APP_I18N_DUPLICATE_DEFAULT")
                && diagnostic.severity().equals("warning")));
        assertEquals("Loan {number}: {status}", catalog.getProperty("default.LOAN"));
        assertEquals("Issued", catalog.getProperty("default.LoanStatus.ISSUED"));
        assertEquals("贷款 {number}：{status}", catalog.getProperty("locale.zh-CN.LOAN"));
        assertFalse(catalog.containsKey("locale.en-US.LOAN"));
        assertEquals("receipt.text", catalog.getProperty("reply.issue.0.target"));
        assertEquals("LoanStatus", catalog.getProperty("reply.issue.0.arg.status.enum"));
        assertEquals("#,##0.00", catalog.getProperty("presentation.zh-CN.number"));
        assertEquals("yyyyMMdd", catalog.getProperty("presentation.zh-CN.date"));
    }

    @Test public void rejectsIncompleteLocaleAndWrongPlaceholderSet() throws Exception {
        Path source = sources();
        var missing = assertThrows(MojoFailureException.class, () -> generate(source));
        assertTrue(missing.getMessage(), missing.getMessage().contains("APP_I18N_MISSING_LOCALE_FILE"));

        Files.writeString(source.resolve("resources/zh-CN.properties"), "LOAN={other} {number}\n");
        var mismatch = assertThrows(MojoFailureException.class, () -> generate(source));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_MISSING_ENUM_LABEL"));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_PLACEHOLDER_WITHOUT_ARGUMENT"));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_ARGUMENT_WITHOUT_PLACEHOLDER"));
    }
}
