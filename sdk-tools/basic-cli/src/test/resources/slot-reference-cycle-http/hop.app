domain hop;
application hopApp { environment testing { deploy hop; } }
i18n {
    defaultLocale "en-US";
    supportedLocales "en-US";
}
template LINKED = "Linked {order}.";
scope { local { plain; shown; linked; } }
@parameter(path="pairs/link", method="POST")
@payload(request="pair.order=body.order", response="order=pair.order, first=pair.a")
{ linked; }
@parameter(path="pairs/show", method="POST")
@payload(request="pair.order=body.order", response="text=pair.text")
{
    shown;
    format pair.text = LINKED(order: pair.order);
}
web { expose plain; expose shown; expose linked; }
