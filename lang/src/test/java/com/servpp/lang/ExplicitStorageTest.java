package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ExplicitStorageTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    private final SppProject project = new SppProject();

    private void compile(String source, String suffix) throws Exception {
        var file = files.newFile("unit" + files.getRoot().list().length + suffix);
        Files.writeString(file.toPath(), source);
        if (suffix.equals(".spp")) new SppCompiler(file, project).compile();
        else new AppCompiler(file, project).compile();
    }

    private static final String STORE = """
            phy {
                repository records { adapter jdbcObjectRepository; config default = true;
                    config datasourceUrl = "jdbc:h2:mem:stock"; config driverClassName = "org.h2.Driver"; }
                backend stockDb { adapter localJdbc; at inventory; repository records;
                    config datasourceUrl = "jdbc:h2:mem:stock"; config driverClassName = "org.h2.Driver"; }
            }
            """;

    @Test public void explicitPersistInheritsTransactionResource() throws Exception {
        compile("domain stock; Entity Item { business(\"SKU\") String sku; long qty; } atomic update save(Item item);", ".spp");
        compile("""
                domain stock;
                tables entities { table ITEMS(Item) { primarykey(Item.sku); } }
                transactions { default at resource inventory; }
                scope { local { persist item upsert keys (sku) save; } }
                """ + STORE, ".app");
        var domain = project.getDomain("stock");
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        assertEquals("inventory", ((SppService)domain.getSppClass("Save")).getScopeItem().getResourceId());
    }

    @Test public void playedRowsUseProviderIndexEvenWhenOwnerAppIsParsedLast() throws Exception {
        compile("domain stock; Entity Item { business(\"SKU\") String sku; long qty; }", ".spp");
        compile("domain kiosk; Role Line { String sku; long qty; } Contract Filter { String sku; } "
                + "atomic query listItems(Filter filter, Line[] lines);", ".spp");
        compile("""
                domain kiosk;
                play Line by stock.Item { sku = sku; qty = qty; }
                scope { local { repository lines where (sku == filter.sku) using records listItems; } }
                phy { repository records { adapter jdbcObjectRepository; config default = true;
                    config datasourceUrl = "jdbc:h2:mem:stock"; config driverClassName = "org.h2.Driver"; } }
                """, ".app");
        compile("domain stock; tables entities { table ITEMS(Item) { primarykey(Item.sku); } }", ".app");
        var domain = project.getDomain("kiosk");
        var errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var service = (SppService)domain.getSppClass("ListItems");
        assertEquals("Item", service.getRepositoryResultProjection("lines").source().getName());
        assertTrue(service.getObjectSnapshotRulesMethod().contains("Item"));
    }
}
