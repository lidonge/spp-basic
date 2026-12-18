package com.servpp.lang;
import com.servpp.lang.models.*;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;
public class PersistenceDeclarationTest {
    private SppDomain compile(String parameters,String modifiers) throws Exception {
        var spp=Files.createTempFile("persistence", ".spp"); var app=Files.createTempFile("persistence", ".app");
        try {
            Files.writeString(spp,"domain rules; Role Stored { string id; long version; long advanceVersionCounter; } atomic update store("+parameters+");");
            Files.writeString(app,"domain rules; scope { local { "+(modifiers.startsWith("quantum ") ? "" : "at resource(records) ")+modifiers+" store; } }");
            SppProject p=new SppProject(); new SppCompiler(spp.toFile(),p).compile(); new AppCompiler(app.toFile(),p).compile();
            return p.getSppDomainMap().get("rules");
        } finally { Files.deleteIfExists(spp); Files.deleteIfExists(app); }
    }
    @Test public void deleteSupportsCompositeCollectionsAndRejectsUpdateVersionGuards() throws Exception {
        var scalar=compile("Stored record", "persist record delete keys (id)");
        assertTrue(scalar.validatePersistenceDeclarations().toString(), scalar.validatePersistenceDeclarations().isEmpty());
        assertTrue(((SppService)scalar.getSppClass("Store")).getPersistenceCompletionStatement().contains(".delete(\"Stored\", "));
        assertTrue(compile("Stored[] records", "persist records delete keys (id, version)")
                .validatePersistenceDeclarations().isEmpty());
        assertFalse(compile("Stored before, Stored after", "persist after delete keys (id) compareVersion(before.version, after.version)")
                .validatePersistenceDeclarations().isEmpty());
    }
    @Test public void generatesWritesAndVersionGuardInsideInvocation() throws Exception {
        var domain=compile("Stored before, Stored after","persist after update keys (id) compareVersion(before.version, after.version)");
        assertTrue(domain.validatePersistenceDeclarations().toString(),domain.validatePersistenceDeclarations().isEmpty());
        var service=(SppService)domain.getSppClass("Store");
        String prepared = service.getPersistencePreparationStatement(), written = service.getPersistenceCompletionStatement();
        assertTrue(prepared, prepared.contains("RepositoryWrites.open(this.$sppRepositorySupplier, $sppTx)"));
        assertTrue(prepared, prepared.contains("var $sppBase = (") && prepared.contains(") before;"));
        assertTrue(written, written.contains(".compareAndSet(\"Stored\", ") && written.contains("\"version\", $sppV0)"));
        assertFalse(written, written.contains(".setVersion("));
    }
    @Test public void versionPathDoesNotEnableAutomaticAdvance() throws Exception {
        String modifiers = "persist record update keys (id) compareVersion(record.advanceVersionCounter)";
        var domain = compile("Stored record", modifiers);
        assertTrue(domain.validatePersistenceDeclarations().toString(), domain.validatePersistenceDeclarations().isEmpty());
        var service = (SppService) domain.getSppClass("Store");
        String written = service.getPersistenceCompletionStatement();
        assertTrue(written, written.contains("\"advanceVersionCounter\", $sppV0)"));
        assertFalse(written, written.contains(".setAdvanceVersionCounter("));

        var advancing = (SppService) compile("Stored record", modifiers + " advanceVersion").getSppClass("Store");
        String advanced = advancing.getPersistenceCompletionStatement();
        assertTrue(advanced, advanced.contains(".setAdvanceVersionCounter(com.servpp.service.repository.RepositoryWrites.nextVersion($sppV0).longValueExact())"));
    }
    @Test public void singleParticipantVersionGuardUsesItsQueryBaseline() throws Exception {
        var d=compile("Stored record","persist record update keys (id) compareVersion(record.version, record.version)");
        assertTrue(d.validatePersistenceDeclarations().toString(), d.validatePersistenceDeclarations().isEmpty());
        var service=(SppService)d.getSppClass("Store");
        assertTrue(service.getPersistencePreparationStatement().contains("RepositoryParticipantSnapshots.requireForWrite(record, $sppRepo, \"Stored\""));
        assertTrue(service.getPersistenceCompletionStatement().contains("\"version\", $sppV0)"));
    }
    @Test public void insertCannotCarryVersionUpdateGuard() throws Exception {
        var d=compile("Stored before, Stored after","persist after insert keys (id) compareVersion(before.version, after.version)");
        assertFalse(d.validatePersistenceDeclarations().isEmpty());
    }
    @Test public void writesSupportCollectionsWithoutScalarVersionGuard() throws Exception {
        var d=compile("Stored[] records","persist records insert keys (id)");
        assertTrue(d.validatePersistenceDeclarations().toString(),d.validatePersistenceDeclarations().isEmpty());
    }
    @Test public void outOfRangeAndRepeatedKeysAreRejected() throws Exception {
        assertFalse(compile("Stored record","persist before insert keys (id)").validatePersistenceDeclarations().isEmpty());
        assertFalse(compile("Stored record","persist record insert keys (id, id)").validatePersistenceDeclarations().isEmpty());
    }    @Test public void quantumPersistenceEnlistsPreparedRecordsWithoutFakeConservationAttributes() throws Exception {
        var domain=compile("Stored record","quantum resource(records) persist record insert keys (id)");
        assertTrue(domain.validatePersistenceDeclarations().toString(),domain.validatePersistenceDeclarations().isEmpty());
        var service=(SppService)domain.getSppClass("Store");
        assertEquals("QUANTUM",service.getTransactionModeName());assertTrue(service.getQuantumServiceAttributes().isEmpty());
    }

}
