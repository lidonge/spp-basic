domain product;

application productService {
    environment testing {
        deploy product;
        quantum {
            system: UNIFIED_STORE;
            resource: shopLedger;
        }
    }
}

header requestContext {
    unique String globalSerialNumber;
    String callerId;
    String requestSerialNumber;
    String callMode;
    String callOrigin;
}

header responseContext {
    String status(Default = "OK");
}

i18n {
    defaultLocale "en-US";
    supportedLocales "en-US", "zh-CN";
}

template PRODUCT_REVISED = "Updated {name}. Price: USD {price}.";

@parameter(path="products/{code}", method="PUT")
@payload(request="Product.productCode=path.code, ProductRevisionAgreement.name=body.name, ProductRevisionAgreement.category=body.category, ProductRevisionAgreement.description=body.description, ProductRevisionAgreement.cost=body.cost",
         response="text=ProductRevisionAgreement.confirmationText")
{
    reviseProduct;
    format ProductRevisionAgreement.confirmationText = PRODUCT_REVISED(name: Product.name, price: Product.cost);
}

tables entities {
    table PRODUCT_FACTS(Product) {
        readCache: invocation;
        primarykey(Product.productCode);
    }
}

map PRODUCT_FACTS {
    description = String(200) description;
}

tables roles {
    table PRODUCT_CATALOGUE(CatalogProduct) {
        primarykey(CatalogProduct.sku);
        index byActive(CatalogProduct.active);
    }
}

scope {
    local(in requestContext, out responseContext) {
        repository catalogProductArray where (active == catalogProduct.active) using shopRecords listCatalogue;
    }
}

web {
    start initializeProductDomain;
    expose reviseProduct;
}
