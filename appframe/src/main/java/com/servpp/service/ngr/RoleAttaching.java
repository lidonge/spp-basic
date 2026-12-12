package com.servpp.service.ngr;

/**
 * A generated atomic service whose request carries role performer sidecars (NGR S4): attaches the performers of each
 * role through the code emitted for its request type. Entry adapters call it before hydrating the request.
 */
public interface RoleAttaching {
    void sppAttachRoles(Object request);
}
