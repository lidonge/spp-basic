package com.servpp.sdk.editor;

import org.eclipse.lsp4j.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** A workspace opened through a directory link must work and every URI must stay in the form the client used. */
public class SymlinkWorkspaceTest {
    // Plain temporary folder: on macOS it sits behind the /var -> /private/var link.
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void worksThroughTheTemporaryFolderPathAsGiven() throws Exception {
        check(temporary.getRoot().toPath());
    }

    @Test public void worksThroughAnExplicitSymbolicLink() throws Exception {
        Path real = temporary.newFolder("real").toPath();
        Path link = temporary.getRoot().toPath().resolve("link");
        Files.createSymbolicLink(link, real);
        check(link);
        assertTrue(Files.isRegularFile(real.resolve("src/main/spp/calls.spp")));
    }

    private void check(Path root) throws Exception {
        Path model = root.resolve("src/main/spp/model.spp");
        Path calls = root.resolve("src/main/spp/calls.spp");
        Files.createDirectories(model.getParent());
        Files.writeString(model, "domain shop; Role Account { int balance; }");
        String text = "domain shop; Scenario run(Account) { }";
        Files.writeString(calls, text);
        String modelUri = model.toUri().toString();
        String callsUri = calls.toUri().toString();
        var document = new TextDocumentIdentifier(callsUri);
        var position = new Position(0, text.indexOf("Account"));
        try (var server = new EditorServer()) {
            var initialize = new InitializeParams();
            initialize.setWorkspaceFolders(List.of(new WorkspaceFolder(root.toUri().toString(), "test")));
            server.initialize(initialize).get(10, TimeUnit.SECONDS);
            var target = server.definition(new DefinitionParams(document, position)).get(10, TimeUnit.SECONDS).getRight().get(0);
            assertEquals(modelUri, target.getTargetUri());
            var references = server.references(new ReferenceParams(document, position, new ReferenceContext(true)))
                    .get(10, TimeUnit.SECONDS);
            assertFalse(references.isEmpty());
            for (Location location : references) assertTrue(location.getUri(), List.of(modelUri, callsUri).contains(location.getUri()));
            var symbols = server.symbol(new WorkspaceSymbolParams("Account")).get(10, TimeUnit.SECONDS).getLeft();
            assertFalse(symbols.isEmpty());
            for (var symbol : symbols) assertEquals(modelUri, symbol.getLocation().getUri());
            String opened = root.resolve("src/main/spp/new.spp").toUri().toString();
            var diagnostics = new java.util.ArrayList<PublishDiagnosticsParams>();
            server.connect(new org.eclipse.lsp4j.services.LanguageClient() {
                @Override public void publishDiagnostics(PublishDiagnosticsParams p) { diagnostics.add(p); }
                @Override public void telemetryEvent(Object o) { }
                @Override public void showMessage(MessageParams m) { }
                @Override public CompletableFuture<MessageActionItem> showMessageRequest(ShowMessageRequestParams p) { return null; }
                @Override public void logMessage(MessageParams m) { }
            });
            server.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(opened, "spp", 1, "domain shop; Role Extra { }")));
            server.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(opened))).get(10, TimeUnit.SECONDS);
            assertFalse(diagnostics.isEmpty());
            for (var published : diagnostics) assertTrue(published.getUri(), published.getUri().startsWith(root.toUri().toString()));
            var outline = server.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(opened))).get(10, TimeUnit.SECONDS);
            assertEquals("Extra", outline.get(0).getRight().getChildren().get(0).getName());
        }
    }
}
