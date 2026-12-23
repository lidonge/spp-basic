domain crew;
application crewApp { environment testing { deploy crew; transactions { mode: LOCAL; resource: crewResource; } } }
tables contracts {
    table ROSTERS(Roster) {
        primarykey(Roster.code);
        index byStarts(Roster.starts);
    }
}
scope { local {
    plan; keep; readRoster; readFrom; readBefore;
    repository rows where (starts >= window.low) first 2 fromLow;
    repository rows where (starts < window.high) first 2 descending beforeHigh;
} }
@parameter(path="rosters/{id}", method="POST")
@payload(request="roster.code=path.id, roster.starts=body.starts", response="code=roster.code, starts=roster.starts")
{ keep; }
web { expose plan; expose keep; expose readRoster; expose readFrom; expose readBefore; }
