package com.servpp.lang;

import com.servpp.lang.general.app.IScopeHandler;
import com.servpp.lang.general.app.RuleBlockHandler;
import com.servpp.lang.models.SppDomain;
import org.antlr.v4.runtime.ParserRuleContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class QueryDiagnosticTest {
    @Test public void missingSourceLocationRetainsTheIndexDiagnostic() throws Exception {
        var handler = new RuleBlockHandler(new java.io.File("storage.app"));
        var domain = new SppDomain("warehouse");
        handler.setSppDomain(domain);
        var report = IScopeHandler.class.getDeclaredMethod("queryError",
                ParserRuleContext.class, String.class, String.class);
        report.setAccessible(true);
        for (var context : new ParserRuleContext[]{null, new ParserRuleContext()}) {
            report.invoke(handler, context, "QUERY_NOT_INDEXED", "Missing index");
            assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().stream()
                    .anyMatch(error -> error.contains("storage.app:1:1 [QUERY_NOT_INDEXED] Missing index")));
        }
    }
}
