domain labels;
application labelApp { environment develop { deploy labels; } }
scope { local { preview; inspectLabel; } }
@parameter(path="preview", method="POST")
@payload(request="label.caption=body.Title", response="Width=label.width") { preview; }
