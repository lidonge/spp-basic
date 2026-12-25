domain stamps;
application stampsDemo { environment testing { deploy stamps; } }
scope { local { stampMarks; stampNested; } }
web { expose stampMarks; expose stampNested; }
