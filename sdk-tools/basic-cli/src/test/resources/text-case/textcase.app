domain textcase;
application textCaseDemo { environment develop { deploy textcase; } }
scope { local { fold; } }
web { expose fold; }
