package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;

import java.io.StringReader;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.xml.sax.InputSource;

public class SpringQueryMapperQuotingTest {
    private static String quote(String sql, Set<String> identifiers) throws Exception {
        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader("<select>" + sql + "</select>")));
        SpringQueryMapper.quoteIdentifiers(document.getDocumentElement(), identifiers);
        return document.getDocumentElement().getTextContent();
    }

    @Test public void quotesGeneratedNamesAndLeavesParametersLiteralsAndAliasesAlone() throws Exception {
        var names = Set.of("GL_JOURNAL", "BUSINESSDAY", "AMOUNT", "DEBITCODE");
        assertEquals("select \"DEBITCODE\" as glCode, sum(\"AMOUNT\") as total from \"GL_JOURNAL\""
                        + " where \"BUSINESSDAY\" = #{day.businessDay} and 'amount' = 'amount'",
                quote("select debitCode as glCode, sum(amount) as total from GL_JOURNAL"
                        + " where businessDay = #{day.businessDay} and 'amount' = 'amount'", names));
    }

    @Test public void aNameThatIsAlsoAnAliasIsQuotedOnlyWhereItIsReadFromATable() throws Exception {
        var names = Set.of("GL_JOURNAL", "BUSINESSDAY", "DEBITCODE");
        assertEquals("select #{d} as businessDay, glCode from (select \"DEBITCODE\" as glCode from \"GL_JOURNAL\""
                        + " where \"BUSINESSDAY\" = #{d}) group by glCode",
                quote("select #{d} as businessDay, glCode from (select debitCode as glCode from GL_JOURNAL"
                        + " where businessDay = #{d}) group by glCode", Set.of("GL_JOURNAL", "BUSINESSDAY", "DEBITCODE", "GLCODE")));
    }
}
