package com.servpp.lang;

import com.servpp.calc.CalcTree;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.expr.HostedPushJava;
import java.nio.file.Files;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class HostedEmptyChainTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void optionalExtremaSkipNullsAndKeepAnEmptySelectionMissing() throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("shelf.spp"), """
                domain shelf;
                Role Block { boolean active; int? bonus; }
                Entity Shelf { String key; quantum long stock; Block[] blocks; }
                Contract Result { int? best; int? least; int count; }
                quantum update read(Shelf, Result) {
                    result.best = shelf.blocks[active].bonus.max;
                    result.least = shelf.blocks[active].bonus.min;
                    result.count = shelf.blocks[active].bonus.max;
                }
                """);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        var domain = project.getDomain("shelf");
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
        var service = (SppService) domain.getSppClass("Read");
        service.setNumericGeneration(true);
        String local = service.getJavaStatements().stream().map(s -> s.getJavaStatement()).collect(Collectors.joining("\n"));
        assertTrue(local, local.contains("ParticipantCollections.max(") && local.contains("ParticipantCollections.min("));

        var app = Files.writeString(folder.resolve("shelf.app"), """
                domain shelf;
                push group Readings services read;
                quantumStore values { attribute Shelf.stock; }
                tables entities { table SHELF(Shelf) { primarykey(Shelf.key); } }
                """);
        new AppCompiler(app.toFile(), project).compile();
        var appErrors = domain.validateAppDeclarations();
        assertTrue(appErrors.toString(), appErrors.isEmpty());
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "Readings");
        String push = HostedPushJava.generate(domain, "Readings", group).java();
        assertTrue(push, push.contains("BigDecimal best = null;"));
        assertTrue(push, push.contains("value != null && (best == null || value.compareTo(best) > 0)"));
        assertTrue(push, push.contains("value != null && (best == null || value.compareTo(best) < 0)"));
    }
}
