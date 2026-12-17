domain links;
application linkApp { environment testing { deploy links; transactions { mode: LOCAL; resource: linkDb; } } }
tables entities {
    table LINKS(LinkRecord) { primarykey(LinkRecord.productCode, LinkRecord.slot); }
    table LINK_REPORTS(LinkReport) { primarykey(LinkReport.code); }
}
scope { local {
    at resource(linkDb) persist linkRecord insert keys (productCode, slot) insertLinkRecord;
    at resource(linkDb) persist linkReport insert keys (code) insertLinkReport;
    composeReport; reportLinks;
    at resource(linkDb) persist linkReport update keys (code) updateLinkReport;
} }
