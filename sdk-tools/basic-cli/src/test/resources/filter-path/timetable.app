domain timetable;
application timetableApp { environment testing { deploy timetable; } }
scope { local { countPlan; filterMissing; loopMissing; } }
web { expose countPlan; expose filterMissing; expose loopMissing; }
