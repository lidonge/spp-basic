package com.servpp.generated.ward;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
class PlayerFactsWritebackSpringTest {
    @Autowired BoxMapper boxes;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MarkService mark;
    @Autowired PeekService peek;

    @Test void aPlayedUpdatePersistsInlineSnapshotAndListFacts() {
        var box = new Box();
        box.setCode("b1");
        var tag = new Tag();
        tag.setName("n");
        box.setTag(tag);
        var note = new Note();
        note.setText("old");
        box.setNote(note);
        var item = new Item();
        item.setName("i");
        box.setItems(List.of(item));
        var transaction = new TransactionTemplate(transactions);
        transaction.execute(status -> boxes.insert(box));

        var key = new Key();
        key.setCode("b1");
        mark.mark(key, null);

        var row = transaction.execute(status -> boxes.findById("b1"));
        assertEquals("Y", row.getNote().getText());
        assertEquals("Z", row.getItems().getFirst().getName());
        assertEquals("X", row.getTag().getName());
        var tab = peek.peek(key, null).tab();
        assertEquals("Y", tab.getNote().getText());
        assertEquals("Z", tab.getItems().getFirst().getName());
        assertEquals("X", tab.getTag().getName());
    }
}
