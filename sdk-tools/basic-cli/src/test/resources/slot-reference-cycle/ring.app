domain ring;
application ringApp { environment testing { deploy ring; } }
scope { local { t11a; t11b; t11c; t11d; t11e; t11f; t13a; t13b; t13c; t13d; t14a; t14b; t16a; t15a; t15b; t17a; t17b; t17c; } }
@parameter(path="pairs/links", method="POST")
@payload(request="pair.order=body.order", response="a=pair.a")
{ t15a; }
@parameter(path="books/lines", method="POST")
@payload(request="book.code=body.code", response="lines=book.lines")
{ t15b; }
@parameter(path="crowds/peer", method="POST")
@payload(request="crowd.code=body.code", response="peer=crowd.peer")
{ t17b; }
@parameter(path="crowds/peers", method="POST")
@payload(request="crowd.code=body.code", response="peers=crowd.peers")
{ t17c; }
web { expose t11a; expose t11b; expose t11c; expose t11d; expose t11e; expose t11f; expose t13a; expose t13b; expose t13c; expose t13d; expose t14a; expose t14b; expose t16a; expose t15a; expose t15b; expose t17a; expose t17b; expose t17c; }
