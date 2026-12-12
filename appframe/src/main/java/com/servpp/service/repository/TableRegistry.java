package com.servpp.service.repository;

import java.util.List;

/** The generated stored forms of one domain's APP tables ({@code <Domain>Tables}). */
public interface TableRegistry {

    List<TableOps> tables();

    /** Every generated atomic service names its domain's registry in emitted code; hosts take the tables from the services they deploy. */
    interface Provider {
        TableRegistry sppTables();
    }
}
