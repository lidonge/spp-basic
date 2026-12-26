package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TsNumericReadsEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void appliesZeroToArrayOperandsAndOrdinaryDecimalLocals() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("reads.spp"), """
                domain reads;
                Enum Interval(int period) { WEEKLY(1) }
                Role Row short row { int count; }
                Contract Reply {
                    int[] values;
                    Interval interval;
                    int period;
                    boolean useInput;
                    decimal(12,2)? input;
                    decimal(12,2)? copied;
                    decimal(12,2) derived;
                }
                atomic calculate inspect(Reply, Row[]) {
                    int index = reply.values[0];
                    int count = rows[index].count + reply.period;
                    reply.period = reply.interval.period;
                    decimal(12,2) selected = reply.useInput ? reply.input : count;
                    reply.copied = (selected);
                    reply.derived = selected == null ? 1 : selected + 2;
                }
                Scenario numericReads = inspect;
                """);
        Files.writeString(source.resolve("reads.app"), """
                domain reads;
                application readsDemo { environment develop { deploy reads; } }
                scope { local { inspect; numericReads; } }
                @parameter(tag="Analysis") { numericReads; }
                web { expose numericReads; }
                """);

        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString()});

        var api = new com.fasterxml.jackson.databind.ObjectMapper().readTree(output.resolve("openapi.json").toFile());
        var operation = api.at("/paths/~1reads~1numeric-reads/post");
        assertTrue(operation.toString(), operation.at("/tags/0").asText().equals("Analysis"));
        var input = api.at("/components/schemas/reads.numericReadsRequest/properties");
        assertEquals("count", input.at("/rows/items/required/0").asText());
        assertTrue(input.toString(), input.at("/reply/properties").has("input"));
        var required = new java.util.HashSet<String>();
        input.at("/reply/required").forEach(field -> required.add(field.asText()));
        assertEquals(api.toString(), java.util.Set.of("period", "useInput", "values"), required);
        var response = api.at("/components/schemas/reads.numericReadsResponse/properties");
        assertTrue(response.toString(), response.at("/reply/properties/derived").isObject());
        assertFalse(response.toString(), response.has("derived"));
        Path nativeOutput = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", nativeOutput.toString()});
        var nativeApi = io.swagger.v3.core.util.Yaml.mapper()
                .readTree(nativeOutput.resolve("openapi/http/reads.spp.yaml").toFile());
        var requestRef = nativeApi.at("/paths/~1reads~1numericReads/put/requestBody/$ref").asText();
        if (requestRef.isEmpty())
            requestRef = nativeApi.at("/paths/~1reads~1numericReads/post/requestBody/$ref").asText();
        var nativeRequest = nativeApi.at(requestRef.substring(1) + "/content/application~1json/schema");
        var nativeRequired = new java.util.HashSet<String>();
        nativeRequest.at("/properties/reply/required").forEach(field -> nativeRequired.add(field.asText()));
        assertEquals(nativeRequest.toString(), required, nativeRequired);

        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("decimal(collect.at(reply.values, decimal(\"0\")))"));
        assertTrue(rules, rules.contains("decimal(collect.atOf(rows, $local_index,"));
        assertTrue(rules, rules.contains("decimal(reply.period)"));
        assertTrue(rules, rules.contains("assignDecimal((reply.useInput ? decimal(reply.input) : decimal($local_count)),"));
        assertTrue(rules, rules.contains("reply.copied = assignDecimal($local_selected,"));
        assertTrue(rules, rules.contains("add(decimal($local_selected), decimal(\"2\"))"));
    }
}
