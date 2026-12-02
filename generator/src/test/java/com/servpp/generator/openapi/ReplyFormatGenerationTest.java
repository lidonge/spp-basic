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
                Contract Receipt short receipt { String text; String account; LoanStatus status; }
                atomic calculate populate(Receipt) { receipt.status = LoanStatus.ISSUED; }
                Scenario serial issue(Receipt) { populate; }
                """);
        Files.writeString(source.resolve("bank.app"), """
                domain bank;
                i18n { defaultLocale "en-US"; supportedLocales "en-US", "zh-CN"; }
                template LOAN = "Loan {account}: {status}";
                @payload(response="text=receipt.text") {
                    issue;
                    format receipt.text = LOAN(account: receipt.account, status: receipt.status);
                }
                """);
        Files.writeString(source.resolve("bank.phy"), """
                domain bank;
                phy { i18n { resources: "resources"; } }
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
                LOAN=贷款 {account}：{status}
                LoanStatus.ISSUED=已发放
                LoanStatus.DECLINED=已拒绝
                """);
        Files.writeString(source.resolve("resources/en-US.properties"), "LOAN=Obsolete {account} {status}\n");
        var findings = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
        Properties catalog;
        try (var diagnostics = com.servpp.lang.lint.CompilerDiagnostics.observe(findings::add)) {
            catalog = generate(source);
        }
        assertTrue(findings.stream().anyMatch(diagnostic -> diagnostic.code().equals("APP_I18N_DUPLICATE_DEFAULT")
                && diagnostic.severity().equals("warning")));
        assertEquals("Loan {account}: {status}", catalog.getProperty("default.LOAN"));
        assertEquals("Issued", catalog.getProperty("default.LoanStatus.ISSUED"));
        assertEquals("贷款 {account}：{status}", catalog.getProperty("locale.zh-CN.LOAN"));
        assertFalse(catalog.containsKey("locale.en-US.LOAN"));
        assertEquals("receipt.text", catalog.getProperty("reply.issue.0.target"));
        assertEquals("LoanStatus", catalog.getProperty("reply.issue.0.arg.status.enum"));
    }

    @Test public void rejectsIncompleteLocaleAndWrongPlaceholderSet() throws Exception {
        Path source = sources();
        var missing = assertThrows(MojoFailureException.class, () -> generate(source));
        assertTrue(missing.getMessage(), missing.getMessage().contains("APP_I18N_MISSING_LOCALE_FILE"));

        Files.writeString(source.resolve("resources/zh-CN.properties"), "LOAN={other} {account}\n");
        var mismatch = assertThrows(MojoFailureException.class, () -> generate(source));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_MISSING_ENUM_LABEL"));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_PLACEHOLDER_WITHOUT_ARGUMENT"));
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("APP_I18N_ARGUMENT_WITHOUT_PLACEHOLDER"));
    }
}
