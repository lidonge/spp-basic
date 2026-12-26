domain nest;
application nestApp { environment testing { deploy nest; } }
scope { local { n1; n2; } }
@parameter(path="pairs/self", method="POST")
@payload(request="pair.order=body.order", response="peer=pair.a.peer")
{ n1; }
@parameter(path="pairs/two", method="POST")
@payload(request="pair.order=body.order", response="peer=pair.a.peer")
{ n2; }
web { expose n1; expose n2; }
