package com.servpp.service.interfaces;

/**
 * A generated typed catalog (reply presenters, prefab functions) that a host installs once before running scenarios.
 * The generated application class installs its domains' catalogs itself; this hook exists for hosts that do not use it
 * (the interim spptest host, until the S8 test facade emits the calls).
 */
public interface GeneratedCatalog {
    void install();
}
