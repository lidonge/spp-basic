package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A generated reply renderer for one scenario: the APP reply formats, translations and presentation patterns are
 * compiled into the implementing code (generated {@code <Domain>Replies}); nothing is looked up at run time.
 */
@FunctionalInterface
public interface ReplyPresenter {
    /** Renders the completed reply facts for the caller's {@code Accept-Language}; never changes the business participants. */
    ObjectNode apply(ObjectNode facts, String acceptLanguage);
}
