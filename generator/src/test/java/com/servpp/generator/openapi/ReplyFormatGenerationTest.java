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
                Scenario issue(Receipt) { populate; }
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

    /** The generated typed reply renderer of the bank domain (the compiler's replacement for constants.properties). */
    private String generate(Path source) throws Exception {
        Path output = temporary.newFolder().toPath();
        GeneratorUtil.execute(source.toFile(), output.resolve("yaml").toFile(),
                output.resolve("java").toFile(), "com.servpp.reply");
        return Files.readString(output.resolve("java/com/servpp/reply/bank/catalog/BankReplies.java"));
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
        String catalog;
        try (var diagnostics = com.servpp.lang.lint.CompilerDiagnostics.observe(findings::add)) {
            catalog = generate(source);
        }
        assertTrue(findings.stream().anyMatch(diagnostic -> diagnostic.code().equals("APP_I18N_DUPLICATE_DEFAULT")
                && diagnostic.severity().equals("warning")));
        assertTrue(catalog, catalog.contains("case \"LOAN\" -> switch (locale) { case \"zh-CN\" -> \"贷款 {number}：{status}\"; default -> \"Loan {number}: {status}\"; };"));
        assertTrue(catalog, catalog.contains("default -> \"Issued\""));
        assertFalse("the default locale has no table of its own", catalog.contains("case \"en-US\""));
        assertTrue(catalog, catalog.contains("ReplyRendering.set(rendered, \"receipt.text\""));
        assertTrue(catalog, catalog.contains("\"status\", display(locale, facts, \"receipt.status\", \"LoanStatus\", false)"));
        assertTrue(catalog, catalog.contains("case \"zh-CN\" -> \"#,##0.00\";"));
        assertTrue(catalog, catalog.contains("case \"zh-CN\" -> \"yyyyMMdd\";"));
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
