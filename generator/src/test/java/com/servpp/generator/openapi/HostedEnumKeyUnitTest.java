package com.servpp.generator.openapi;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * An enum owner key (group value Orders Account on Account.id with an enum id) is accepted in a push group, and the
 * generated hosted unit holds and passes that key as a String: the enum wire value, which is what QService looks up.
 */
public class HostedEnumKeyUnitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain book;
            %s
            Role Desk { %s side; int turns; }
            Role Reserve { String id; quantum long amount; }
            quantum update record(Desk) { desk.turns = 1; }
            quantum update turn(Desk, Reserve) { if (reserve.amount == 0) { desk.turns += 1; } }
            """;
    private static final String APP = """
            domain book;
            application store { deploy book; }
            quantumStore localValues { attribute Reserve.amount; }
            primary { Desk.side; Reserve.id; }
            schedule turn(Desk, Reserve) after record;
            push group Book services record, turn;
            group value Book Reserve on Desk.side;
            """;

    private String hosted(String enumDeclaration, String keyType) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        try (var input = getClass().getResourceAsStream("/hosted-members/book.phy")) { Files.copy(input, source.resolve("book.phy")); }
        Files.writeString(source.resolve("book.spp"), SPP.formatted(enumDeclaration, keyType));
        Files.writeString(source.resolve("book.app"), APP);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("book")));
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "Book");
        return HostedPushJava.generate(inspected.get(), "Book", group).java();
    }

    @Test public void anEnumOwnerKeyIsHeldAndPassedAsItsWireString() throws Exception {
        String text = hosted("Enum Side { BUY:\"B\", SELL:\"S\" }", "Side");
        String plain = hosted("", "String");
        // the key travels as the member codes of the wire (the first alias), and the row holds and hands out a String
        assertTrue(text, text.contains("PW_E0_0 = {\"B\", \"S\"}"));
        for (String generated : List.of(text, plain)) {
            assertTrue(generated, generated.contains("private String field_side;"));
            assertTrue(generated, generated.contains("parameter_Desk.field_side = (String) value;"));
            assertTrue(generated, generated.contains("Object parameter_$sppSchedule0_key = parameter_Desk.field(0);"));
            assertTrue(generated, generated.contains("call.resident(\"Reserve\", 1, parameter_$sppSchedule0_key)"));
        }
        assertFalse(text, text.contains("Side field_side"));
    }
}
