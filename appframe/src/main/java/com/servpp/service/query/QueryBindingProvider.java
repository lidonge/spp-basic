package com.servpp.service.query;

import java.util.List;

/** Implemented by generated query services that APP binds to a {@link QueryProvider}. */
public interface QueryBindingProvider {
    List<QueryBinding> getQueryBindings();
}
