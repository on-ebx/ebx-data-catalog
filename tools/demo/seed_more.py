#!/usr/bin/env python3
"""Second seed for the demo catalog, after catalogdemo_more.sql has been loaded and the scan,
sample and profile flows of DEMO_H2 have run on it. Through Data Services, idempotent:

  * a MARKETING domain and descriptions on every domain;
  * ownership, business names, descriptions, SLA, popularity and tags on the 20 assets;
  * 14 more glossary terms with synonyms, linked to the matching columns;
  * 6 more data products (published, draft, deprecated);
  * table- and column-level lineage of the four new views and of the invoice chain (MANUAL origin;
    openlineage_more.py adds the dbt/Airflow/Power BI edges with jobs and runs);
  * a history of access requests and alerts in final states (nothing is launched: only PENDING
    requests and NEW alerts start a workflow).
Assets deliberately left undocumented (ORDER_LINE, INVENTORY) keep a low trust score for contrast.
"""
import os, json, base64, urllib.request, sys

B = "http://localhost:8080/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
A = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
NOW = "2026-09-13T08:00:00"


def call(m, p, body=None):
    r = urllib.request.Request(B + p, method=m, headers={"Authorization": A, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=60) as x:
            raw = x.read().decode()
            return x.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


def rows(table):
    s, d = call("GET", f"/{table}?pageSize=10000")
    if s != 200:
        sys.exit(f"GET {table}: {s} {d}")
    return [{k: v.get("content") for k, v in r["content"].items()} for r in d["rows"]]


def c(v):
    if isinstance(v, list):
        return {"content": [{"content": x} for x in v]}
    return {"content": v}


def upsert(table, key, fields):
    body = {"content": {k: c(v) for k, v in fields.items()}}
    s, _ = call("GET", f"/{table}/{key}")
    if s == 200:
        return "PUT", call("PUT", f"/{table}/{key}", body)[0]
    return "POST", call("POST", f"/{table}", {"rows": [body]})[0]


def update_by_key(table, key_field, key, content):
    """Audit D-07: a catalog record is addressed by its natural key in the body (POST ?updateOrInsert=true, partial
    update), never in the URL: an asset key (source:qualifiedName) can hold slashes, refused encoded in a path."""
    content = dict(content)
    content[key_field] = c(key)
    return call("POST", f"/{table}?updateOrInsert=true", {"rows": [{"content": content}]})


# ------------------------------------------------------------------ domains
DOMAINS = [
    ("CUSTOMER", "Customer", "Everything describing who buys from us: accounts, contact channels, segments, consent.", 10),
    ("SALES", "Sales", "Orders, order lines and their lifecycle from basket to shipment.", 20),
    ("FINANCE", "Finance", "Revenue, invoicing, payments and the figures reported to the board.", 30),
    ("PRODUCT", "Product & supply", "Products, suppliers, purchase prices and stock positions.", 40),
    ("MARKETING", "Marketing", "Campaigns, leads and attribution; personal data under marketing consent.", 50),
    ("HR", "Human resources", "Employees, organisation and payroll: restricted by default.", 60),
    ("REFERENCE", "Reference data", "Shared code lists (countries, currencies) governed in ON EBX.", 90),
]
for code, label, desc, order in DOMAINS:
    print("Domain", code, *upsert("Domain", code, {"code": code, "label": label, "description": desc, "displayOrder": order}))

# ------------------------------------------------------------------ assets
assets = {a["qualifiedName"]: a for a in rows("Asset")}
aid = lambda qn: assets[qn]["assetKey"]  # what a foreign key to the asset holds (audit D-07)

ASSETS = {  # qualifiedName: (businessName, description, domain, owner, steward, expert, refresh, sla, reads30d, tags)
    "SALES.ORDER_LINE": ("Order lines", None, "SALES", "sales-ops@corp.example", None, None, "HOURLY", None, 2980, []),
    "SALES.CUSTOMER_LTV": ("Customer lifetime value", "Number of non-cancelled orders and net amount spent per customer since the first order. Refreshed with the orders.",
                           "CUSTOMER", "crm-team@corp.example", "marie.martin@corp.example", "jean.bernard@corp.example", "HOURLY", "Follows SALES.ORDERS", 2310, ["CERTIFIED"]),
    "FINANCE.INVOICE": ("Invoices", "One invoice per non-cancelled order, with tax split and settlement status (OPEN, PAID, OVERDUE, CREDITED). Source: the billing engine.",
                        "FINANCE", "finance-ar@corp.example", "sophie.dubois@corp.example", "luc.rossi@corp.example", "DAILY", "Available by 06:30 every day", 3120, []),
    "FINANCE.PAYMENT": ("Payments received", "Payments matched to invoices. Payer bank and card data are restricted (PCI): use the masked view for analytics.",
                        "FINANCE", "finance-ar@corp.example", "sophie.dubois@corp.example", "luc.rossi@corp.example", "DAILY", "Available by 06:30 every day", 640, []),
    "FINANCE.MONTHLY_REVENUE": ("Monthly net revenue", "Net revenue, order count and average order value per month, country and currency. The figure presented to the board every month.",
                                "FINANCE", "finance-bi@corp.example", "sophie.dubois@corp.example", "luc.rossi@corp.example", "DAILY", "Available by 07:00 every working day", 7480, ["CERTIFIED", "GOLDEN_SOURCE"]),
    "HR.DEPARTMENT": ("Departments", "Organisation units with cost centre, manager and headcount budget.", "HR", "hr-data@corp.example", "anna.schmidt@corp.example", None, "WEEKLY", None, 210, []),
    "PRODUCT.PRODUCT": ("Products", "Sellable products, one row per SKU, with list price, last purchase price and supplier.",
                        "PRODUCT", "product-data@corp.example", "ines.nguyen@corp.example", "paul.martin@corp.example", "DAILY", "Nightly from the PIM", 2760, ["GOLDEN_SOURCE"]),
    "PRODUCT.SUPPLIER": ("Suppliers", "Suppliers with contact, VAT number and bank details used by the payment runs.",
                         "PRODUCT", "purchasing@corp.example", "ines.nguyen@corp.example", None, "DAILY", "Nightly from the ERP", 430, []),
    "PRODUCT.INVENTORY": ("Stock positions", None, "PRODUCT", None, None, None, "REALTIME", None, 5120, []),
    "PRODUCT.PRODUCT_MARGIN": ("Product margin", "Unit margin and margin rate per product from list and cost prices. Supplier cost is confidential.",
                               "PRODUCT", "product-data@corp.example", "ines.nguyen@corp.example", "paul.martin@corp.example", "DAILY", "Nightly", 980, []),
    "MARKETING.CAMPAIGN": ("Campaigns", "Marketing campaigns with channel, dates, budget and owner.", "MARKETING", "marketing-ops@corp.example", "ines.nguyen@corp.example", None, "DAILY", None, 560, []),
    "MARKETING.LEAD": ("Leads", "Leads captured by campaigns and synchronised from the CRM every night. Personal data: only usable with marketing consent.",
                       "MARKETING", "marketing-ops@corp.example", "ines.nguyen@corp.example", "jean.bernard@corp.example", "DAILY", "Nightly from the CRM", 1890, []),
    "MARKETING.CAMPAIGN_PERFORMANCE": ("Campaign performance", "Leads, conversions and cost per lead for every campaign. Contains no personal data: safe to share.",
                                       "MARKETING", "marketing-ops@corp.example", "ines.nguyen@corp.example", None, "DAILY", "Nightly", 2240, ["CERTIFIED"]),
    "REFERENCE.COUNTRY": ("Countries", "ISO 3166 countries the shop ships to, with currency and standard VAT rate. Governed in ON EBX (Reference data dataspace).",
                          "REFERENCE", "data-office@corp.example", "sophie.dubois@corp.example", None, "ON_DEMAND", "Published from ON EBX on change", 6400, ["GOLDEN_SOURCE", "CERTIFIED"]),
    "REFERENCE.CURRENCY": ("Currencies", "ISO 4217 currencies accepted by the shop. Governed in ON EBX.", "REFERENCE", "data-office@corp.example", "sophie.dubois@corp.example", None, "ON_DEMAND", "Published from ON EBX on change", 3900, ["GOLDEN_SOURCE", "CERTIFIED"]),
    "SALES.CUSTOMER": (None, "Customers of the web shop, one row per account. Contact channels and bank details are personal data.", None, None, None, None, None, None, None, []),
    "SALES.ORDERS": (None, "Orders placed on the web shop; GROSS_PRICE before discount. Cancelled orders are kept with STATUS = CANCELLED.", None, None, None, None, None, None, None, ["CERTIFIED"]),
    "HR.EMPLOYEE": (None, "Employees with pay. Restricted: salaries and social security numbers.", None, None, None, None, None, None, None, []),
}
for qn, (bn, desc, dom, owner, steward, expert, refresh, sla, reads, tags) in ASSETS.items():
    if qn not in assets:
        print("asset missing:", qn); continue
    f = {}
    for k, v in [("businessName", bn), ("description", desc), ("domain", dom), ("owner", owner), ("steward", steward), ("technicalExpert", expert),
                 ("refreshFrequency", refresh), ("slaDescription", sla), ("queryCount30d", reads)]:
        if v is not None:
            f[k] = v
    if tags:
        f["tags"] = tags
    if refresh:
        f["lastRefreshedAt"] = "2026-09-13T06:30:00" if refresh in ("DAILY", "HOURLY", "REALTIME") else "2026-09-08T06:30:00"
    print("Asset", qn, update_by_key("Asset", "assetKey", aid(qn), {k: c(v) for k, v in f.items()})[0])

# the Power BI dataset created by the OpenLineage import: make it look like what it is
if "Revenue dashboard" in assets:
    print("Asset Revenue dashboard", update_by_key("Asset", "assetKey", aid("Revenue dashboard"), {
        "kind": c("DASHBOARD"), "businessName": c("Revenue dashboard (Power BI)"), "domain": c("FINANCE"), "owner": c("finance-bi@corp.example"),
        "technicalExpert": c("luc.rossi@corp.example"), "refreshFrequency": c("DAILY"), "queryCount30d": c(12800),
        "description": c("Power BI report used by the CFO office: monthly net revenue by country and segment. Refreshed every morning after FINANCE.REVENUE."),
        "url": c("https://app.powerbi.example/groups/finance-workspace/reports/revenue")})[0])
    print("Source OL_POWERBI", call("PUT", "/Source/OL_POWERBI_FINANCE_WORKSPACE", {"content": {"label": c("Power BI - Finance workspace"), "platform": c("BI"),
          "description": c("Created automatically by the first OpenLineage event of the Power BI refresh job."), "owner": c("finance-bi@corp.example")}})[0])

# ------------------------------------------------------------------ glossary
TERMS = [
    ("PRODUCT", "Product", "An item the company sells, identified by its SKU. A product has one supplier and one list price at a time.", ["article", "item", "SKU", "produit", "référence"], "PRODUCT", ["NET_REVENUE"]),
    ("SUPPLIER", "Supplier", "A third party the company buys products from. Identified by its VAT number in the ERP.", ["vendor", "fournisseur", "provider"], "PRODUCT", ["PRODUCT"]),
    ("STOCK_ON_HAND", "Stock on hand", "Physical quantity of a product in a warehouse, including reserved units.", ["inventory", "stock", "on hand", "quantité en stock"], "PRODUCT", ["PRODUCT"]),
    ("INVOICE", "Invoice", "The document requesting payment for an order; one invoice per non-cancelled order.", ["facture", "bill", "AR document"], "FINANCE", ["ORDER", "PAYMENT"]),
    ("PAYMENT", "Payment", "Money received from a customer and matched to an invoice.", ["règlement", "encaissement", "settlement", "cash-in"], "FINANCE", ["INVOICE"]),
    ("UNIT_MARGIN", "Unit margin", "List price minus last purchase price of a product, excluding tax.", ["marge", "margin", "gross margin", "markup"], "FINANCE", ["PRODUCT", "NET_REVENUE"]),
    ("LIFETIME_VALUE", "Customer lifetime value", "Net amount a customer has spent since their first order, cancelled orders excluded.", ["LTV", "CLV", "valeur client", "customer value"], "CUSTOMER", ["CUSTOMER", "NET_REVENUE"]),
    ("AVG_ORDER_VALUE", "Average order value", "Net revenue divided by the number of non-cancelled orders over a period.", ["AOV", "panier moyen", "average basket"], "FINANCE", ["NET_REVENUE", "ORDER"]),
    ("CAMPAIGN", "Campaign", "A time-boxed marketing action on one channel with a budget and an owner.", ["campagne", "marketing action", "promotion"], "MARKETING", ["LEAD"]),
    ("LEAD", "Lead", "A prospect captured by a campaign; becomes a customer when converted.", ["prospect", "contact", "opportunity", "piste"], "MARKETING", ["CAMPAIGN", "CUSTOMER"]),
    ("CONVERSION", "Conversion", "A lead that placed a first order; the conversion is attributed to the lead's campaign.", ["converted lead", "acquisition", "transformation"], "MARKETING", ["LEAD", "CUSTOMER"]),
    ("COST_PER_LEAD", "Cost per lead", "Campaign budget divided by the number of leads it captured.", ["CPL", "coût par lead", "acquisition cost"], "MARKETING", ["CAMPAIGN", "LEAD"]),
    ("DEPARTMENT", "Department", "An organisation unit with a cost centre and a manager.", ["service", "business unit", "org unit", "cost centre"], "HR", ["EMPLOYEE"]),
    ("COUNTRY", "Country", "ISO 3166-1 country; the shop ships to a closed list governed in ON EBX.", ["pays", "market", "ISO country", "nation"], "REFERENCE", []),
    ("CURRENCY", "Currency", "ISO 4217 currency an order or invoice is expressed in.", ["devise", "monnaie", "ISO 4217"], "REFERENCE", ["COUNTRY"]),
    ("MARKETING_CONSENT", "Marketing consent", "Explicit agreement of a person to receive marketing communication (GDPR art. 6). Without it a lead cannot be contacted.", ["opt-in", "consentement", "GDPR consent", "RGPD"], "MARKETING", ["LEAD"]),
]
for code, label, definition, synonyms, domain, related in TERMS:
    print("GlossaryTerm", code, *upsert("GlossaryTerm", code, {"code": code, "label": label, "definition": definition, "synonyms": synonyms, "domain": domain,
                                                             "status": "APPROVED" if code not in ("CONVERSION", "STOCK_ON_HAND") else "DRAFT",
                                                             "owner": "data-office@corp.example", "relatedTerms": related}))

LINKS = {  # column key suffix -> term
    "PRODUCT.PRODUCT.PRODUCT_ID": "PRODUCT", "SALES.ORDER_LINE.PRODUCT_ID": "PRODUCT", "PRODUCT.INVENTORY.PRODUCT_ID": "PRODUCT", "PRODUCT.PRODUCT_MARGIN.PRODUCT_ID": "PRODUCT",
    "PRODUCT.SUPPLIER.SUPPLIER_ID": "SUPPLIER", "PRODUCT.PRODUCT.SUPPLIER_ID": "SUPPLIER", "PRODUCT.INVENTORY.ON_HAND": "STOCK_ON_HAND",
    "FINANCE.INVOICE.INVOICE_ID": "INVOICE", "FINANCE.PAYMENT.INVOICE_ID": "INVOICE", "FINANCE.PAYMENT.PAYMENT_ID": "PAYMENT",
    "PRODUCT.PRODUCT_MARGIN.UNIT_MARGIN": "UNIT_MARGIN", "SALES.CUSTOMER_LTV.LIFETIME_VALUE": "LIFETIME_VALUE", "FINANCE.MONTHLY_REVENUE.AVG_ORDER_VALUE": "AVG_ORDER_VALUE",
    "FINANCE.MONTHLY_REVENUE.NET_REVENUE": "NET_REVENUE", "MARKETING.CAMPAIGN.CAMPAIGN_ID": "CAMPAIGN", "MARKETING.LEAD.CAMPAIGN_ID": "CAMPAIGN",
    "MARKETING.CAMPAIGN_PERFORMANCE.CAMPAIGN_ID": "CAMPAIGN", "MARKETING.LEAD.LEAD_ID": "LEAD", "MARKETING.CAMPAIGN_PERFORMANCE.LEAD_COUNT": "LEAD",
    "MARKETING.CAMPAIGN_PERFORMANCE.CONVERSIONS": "CONVERSION", "MARKETING.CAMPAIGN_PERFORMANCE.COST_PER_LEAD": "COST_PER_LEAD",
    "HR.DEPARTMENT.DEPT_CODE": "DEPARTMENT", "REFERENCE.COUNTRY.ISO2": "COUNTRY", "SALES.CUSTOMER.COUNTRY": "COUNTRY", "PRODUCT.SUPPLIER.COUNTRY": "COUNTRY",
    "MARKETING.LEAD.COUNTRY": "COUNTRY", "FINANCE.REVENUE.COUNTRY": "COUNTRY", "REFERENCE.CURRENCY.CODE": "CURRENCY", "SALES.ORDERS.CURRENCY": "CURRENCY",
    "FINANCE.INVOICE.CURRENCY": "CURRENCY", "FINANCE.REVENUE.CURRENCY": "CURRENCY", "MARKETING.LEAD.CONSENT_MARKETING": "MARKETING_CONSENT",
    "SALES.CUSTOMER_LTV.CUSTOMER_ID": "CUSTOMER", "FINANCE.INVOICE.CUSTOMER_ID": "CUSTOMER", "MARKETING.LEAD.CONVERTED_CUSTOMER_ID": "CUSTOMER",
    "SALES.ORDER_LINE.ORDER_ID": "ORDER", "FINANCE.INVOICE.ORDER_ID": "ORDER", "HR.DEPARTMENT.MANAGER_EMP_ID": "EMPLOYEE",
}
DESCRIPTIONS = {  # column key suffix -> business description (raises the documentation part of the trust score)
    "FINANCE.MONTHLY_REVENUE.NET_REVENUE": "Sum of NET_REVENUE of FINANCE.REVENUE for the month (gross minus discount, cancelled orders excluded).",
    "FINANCE.MONTHLY_REVENUE.REVENUE_MONTH": "Calendar month of the order date, yyyy-MM.",
    "SALES.CUSTOMER_LTV.LIFETIME_VALUE": "Sum of gross price minus discount over the customer's non-cancelled orders.",
    "MARKETING.CAMPAIGN_PERFORMANCE.COST_PER_LEAD": "BUDGET / LEAD_COUNT; empty when the campaign captured no lead.",
    "MARKETING.LEAD.CONSENT_MARKETING": "TRUE when the person opted in to marketing communication (GDPR).",
    "MARKETING.LEAD.SCORE": "Lead score 0-100 computed by the marketing automation tool.",
    "PRODUCT.PRODUCT_MARGIN.MARGIN_RATE": "(LIST_PRICE - COST_PRICE) / LIST_PRICE.",
    "FINANCE.PAYMENT.PSP_REFERENCE": "Reference returned by the payment service provider; use it for reconciliation instead of card data.",
    "FINANCE.INVOICE.STATUS": "OPEN, PAID, OVERDUE (due date passed, unpaid) or CREDITED (credit note issued).",
    "REFERENCE.COUNTRY.VAT_RATE": "Standard VAT rate in percent; empty where VAT does not apply.",
}
columns = rows("Column")
colid = {cc["columnKey"]: cc for cc in columns}
for cc in columns:
    key = cc.get("columnKey") or ""
    f = {}
    for suffix, term in LINKS.items():
        if key.endswith(":" + suffix) and not cc.get("glossaryTerm"):
            f["glossaryTerm"] = term
    for suffix, desc in DESCRIPTIONS.items():
        if key.endswith(":" + suffix) and not cc.get("description"):
            f["description"] = desc
    if f:
        print("Column", key, update_by_key("Column", "columnKey", key, {k: c(v) for k, v in f.items()})[0])

# ------------------------------------------------------------------ data products
PRODUCTS = [
    ("PRODUCT_CATALOG", "Product catalog", "Products with supplier, prices and margin, ready for merchandising and pricing analyses. Cost prices are confidential.",
     "PRODUCT", "product-data@corp.example", "paul.martin@corp.example", ["PRODUCT.PRODUCT", "PRODUCT.SUPPLIER", "PRODUCT.PRODUCT_MARGIN"], "DAILY", "Nightly from the PIM and the ERP", "PUBLISHED", ["GOLDEN_SOURCE"]),
    ("ORDER_TO_CASH", "Order to cash", "Orders, invoices and payments joined end to end: DSO, overdue and collection follow-up. Payment data is masked.",
     "FINANCE", "finance-ar@corp.example", "luc.rossi@corp.example", ["SALES.ORDERS", "FINANCE.INVOICE", "FINANCE.PAYMENT"], "DAILY", "Available by 06:30 every day", "PUBLISHED", []),
    ("MARKETING_ATTRIBUTION", "Marketing attribution", "Campaign performance and conversions, without personal data. The dataset behind the weekly marketing review.",
     "MARKETING", "marketing-ops@corp.example", "ines.nguyen@corp.example", ["MARKETING.CAMPAIGN", "MARKETING.CAMPAIGN_PERFORMANCE"], "DAILY", "Nightly", "PUBLISHED", ["CERTIFIED"]),
    ("BOARD_REVENUE", "Board revenue pack", "Monthly net revenue by country and segment as presented to the board, with the Power BI report.",
     "FINANCE", "finance-bi@corp.example", "luc.rossi@corp.example", ["FINANCE.MONTHLY_REVENUE", "Revenue dashboard"], "MONTHLY", "Closed on the 5th working day", "PUBLISHED", ["CERTIFIED", "GOLDEN_SOURCE"]),
    ("STOCK_POSITIONS", "Stock positions", None, "PRODUCT", None, None, ["PRODUCT.INVENTORY"], "REALTIME", None, "DRAFT", []),
    ("REFERENCE_CODES", "Reference code lists", "Countries and currencies governed in ON EBX and published to every platform.",
     "REFERENCE", "data-office@corp.example", None, ["REFERENCE.COUNTRY", "REFERENCE.CURRENCY"], "ON_DEMAND", "Published on change", "PUBLISHED", ["GOLDEN_SOURCE"]),
    ("LEGACY_SALES_EXTRACT", "Legacy sales extract", "Flat sales extract used by the previous BI tool. Replaced by Revenue KPIs; will be removed at year end.",
     "SALES", "sales-ops@corp.example", None, ["SALES.ORDERS", "SALES.ORDER_LINE"], "WEEKLY", None, "DEPRECATED", ["DEPRECATED"]),
]
for code, name, desc, domain, owner, expert, members, refresh, sla, status, tags in PRODUCTS:
    f = {"code": code, "name": name, "domain": domain, "assets": [aid(m) for m in members if m in assets], "refreshFrequency": refresh, "status": status,
         "lastRefreshedAt": "2026-09-13T06:30:00" if refresh in ("DAILY", "REALTIME") else "2026-09-05T06:30:00"}
    for k, v in [("description", desc), ("owner", owner), ("technicalExpert", expert), ("slaDescription", sla)]:
        if v:
            f[k] = v
    if tags:
        f["tags"] = tags
    print("DataProduct", code, *upsert("DataProduct", code, f))

# ------------------------------------------------------------------ lineage (manual)
EDGES = [  # from, to, type, expression
    ("FINANCE.REVENUE.ORDER_DATE", "FINANCE.MONTHLY_REVENUE.REVENUE_MONTH", "TRANSFORMATION", "FORMATDATETIME(ORDER_DATE, 'yyyy-MM')"),
    ("FINANCE.REVENUE.COUNTRY", "FINANCE.MONTHLY_REVENUE.COUNTRY", "IDENTITY", "COUNTRY (group by)"),
    ("FINANCE.REVENUE.CURRENCY", "FINANCE.MONTHLY_REVENUE.CURRENCY", "IDENTITY", "CURRENCY (group by)"),
    ("FINANCE.REVENUE.ORDER_ID", "FINANCE.MONTHLY_REVENUE.ORDER_COUNT", "AGGREGATION", "COUNT(*)"),
    ("FINANCE.REVENUE.NET_REVENUE", "FINANCE.MONTHLY_REVENUE.NET_REVENUE", "AGGREGATION", "SUM(NET_REVENUE)"),
    ("FINANCE.REVENUE.NET_REVENUE", "FINANCE.MONTHLY_REVENUE.AVG_ORDER_VALUE", "AGGREGATION", "AVG(NET_REVENUE)"),
    ("SALES.CUSTOMER.CUSTOMER_ID", "SALES.CUSTOMER_LTV.CUSTOMER_ID", "IDENTITY", "CUSTOMER_ID"),
    ("SALES.CUSTOMER.SEGMENT", "SALES.CUSTOMER_LTV.SEGMENT", "IDENTITY", "SEGMENT"),
    ("SALES.CUSTOMER.COUNTRY", "SALES.CUSTOMER_LTV.COUNTRY", "IDENTITY", "COUNTRY"),
    ("SALES.ORDERS.ORDER_ID", "SALES.CUSTOMER_LTV.ORDER_COUNT", "AGGREGATION", "COUNT(O.ORDER_ID) WHERE O.STATUS <> 'CANCELLED'"),
    ("SALES.ORDERS.GROSS_PRICE", "SALES.CUSTOMER_LTV.LIFETIME_VALUE", "AGGREGATION", "SUM(GROSS_PRICE - COALESCE(DISCOUNT, 0))"),
    ("SALES.ORDERS.DISCOUNT", "SALES.CUSTOMER_LTV.LIFETIME_VALUE", "AGGREGATION", "SUM(GROSS_PRICE - COALESCE(DISCOUNT, 0))"),
    ("SALES.ORDERS.ORDER_DATE", "SALES.CUSTOMER_LTV.FIRST_ORDER_DATE", "AGGREGATION", "MIN(ORDER_DATE)"),
    ("SALES.ORDERS.ORDER_DATE", "SALES.CUSTOMER_LTV.LAST_ORDER_DATE", "AGGREGATION", "MAX(ORDER_DATE)"),
    ("MARKETING.CAMPAIGN.CAMPAIGN_ID", "MARKETING.CAMPAIGN_PERFORMANCE.CAMPAIGN_ID", "IDENTITY", "CAMPAIGN_ID"),
    ("MARKETING.CAMPAIGN.NAME", "MARKETING.CAMPAIGN_PERFORMANCE.NAME", "IDENTITY", "NAME"),
    ("MARKETING.CAMPAIGN.CHANNEL", "MARKETING.CAMPAIGN_PERFORMANCE.CHANNEL", "IDENTITY", "CHANNEL"),
    ("MARKETING.CAMPAIGN.BUDGET", "MARKETING.CAMPAIGN_PERFORMANCE.BUDGET", "IDENTITY", "BUDGET"),
    ("MARKETING.LEAD.LEAD_ID", "MARKETING.CAMPAIGN_PERFORMANCE.LEAD_COUNT", "AGGREGATION", "COUNT(L.LEAD_ID)"),
    ("MARKETING.LEAD.STATUS", "MARKETING.CAMPAIGN_PERFORMANCE.CONVERSIONS", "AGGREGATION", "SUM(CASE WHEN L.STATUS = 'CONVERTED' THEN 1 ELSE 0 END)"),
    ("MARKETING.CAMPAIGN.BUDGET", "MARKETING.CAMPAIGN_PERFORMANCE.COST_PER_LEAD", "TRANSFORMATION", "BUDGET / COUNT(L.LEAD_ID)"),
    ("MARKETING.LEAD.LEAD_ID", "MARKETING.CAMPAIGN_PERFORMANCE.COST_PER_LEAD", "TRANSFORMATION", "BUDGET / COUNT(L.LEAD_ID)"),
    ("PRODUCT.PRODUCT.PRODUCT_ID", "PRODUCT.PRODUCT_MARGIN.PRODUCT_ID", "IDENTITY", "PRODUCT_ID"),
    ("PRODUCT.PRODUCT.SKU", "PRODUCT.PRODUCT_MARGIN.SKU", "IDENTITY", "SKU"),
    ("PRODUCT.PRODUCT.NAME", "PRODUCT.PRODUCT_MARGIN.NAME", "IDENTITY", "NAME"),
    ("PRODUCT.PRODUCT.CATEGORY", "PRODUCT.PRODUCT_MARGIN.CATEGORY", "IDENTITY", "CATEGORY"),
    ("PRODUCT.SUPPLIER.NAME", "PRODUCT.PRODUCT_MARGIN.SUPPLIER_NAME", "JOIN", "S.NAME via S.SUPPLIER_ID = P.SUPPLIER_ID"),
    ("PRODUCT.PRODUCT.LIST_PRICE", "PRODUCT.PRODUCT_MARGIN.LIST_PRICE", "IDENTITY", "LIST_PRICE"),
    ("PRODUCT.PRODUCT.COST_PRICE", "PRODUCT.PRODUCT_MARGIN.COST_PRICE", "IDENTITY", "COST_PRICE"),
    ("PRODUCT.PRODUCT.LIST_PRICE", "PRODUCT.PRODUCT_MARGIN.UNIT_MARGIN", "TRANSFORMATION", "LIST_PRICE - COST_PRICE"),
    ("PRODUCT.PRODUCT.COST_PRICE", "PRODUCT.PRODUCT_MARGIN.UNIT_MARGIN", "TRANSFORMATION", "LIST_PRICE - COST_PRICE"),
    ("PRODUCT.PRODUCT.LIST_PRICE", "PRODUCT.PRODUCT_MARGIN.MARGIN_RATE", "TRANSFORMATION", "(LIST_PRICE - COST_PRICE) / LIST_PRICE"),
    ("PRODUCT.PRODUCT.COST_PRICE", "PRODUCT.PRODUCT_MARGIN.MARGIN_RATE", "TRANSFORMATION", "(LIST_PRICE - COST_PRICE) / LIST_PRICE"),
    # the billing engine: orders -> invoices -> payments
    ("SALES.ORDERS.ORDER_ID", "FINANCE.INVOICE.ORDER_ID", "IDENTITY", "ORDER_ID"),
    ("SALES.ORDERS.CUSTOMER_ID", "FINANCE.INVOICE.CUSTOMER_ID", "IDENTITY", "CUSTOMER_ID"),
    ("SALES.ORDERS.ORDER_DATE", "FINANCE.INVOICE.ISSUED_ON", "TRANSFORMATION", "ORDER_DATE + 1 day"),
    ("SALES.ORDERS.ORDER_DATE", "FINANCE.INVOICE.DUE_ON", "TRANSFORMATION", "ORDER_DATE + 31 days"),
    ("SALES.ORDERS.GROSS_PRICE", "FINANCE.INVOICE.AMOUNT_EXCL_TAX", "TRANSFORMATION", "GROSS_PRICE - COALESCE(DISCOUNT, 0)"),
    ("SALES.ORDERS.DISCOUNT", "FINANCE.INVOICE.AMOUNT_EXCL_TAX", "TRANSFORMATION", "GROSS_PRICE - COALESCE(DISCOUNT, 0)"),
    ("FINANCE.INVOICE.AMOUNT_EXCL_TAX", "FINANCE.INVOICE.TAX_AMOUNT", "TRANSFORMATION", "AMOUNT_EXCL_TAX * VAT_RATE"),
    ("REFERENCE.COUNTRY.VAT_RATE", "FINANCE.INVOICE.TAX_AMOUNT", "JOIN", "VAT_RATE of the customer's country"),
    ("SALES.ORDERS.CURRENCY", "FINANCE.INVOICE.CURRENCY", "IDENTITY", "CURRENCY"),
    ("SALES.ORDERS.STATUS", "FINANCE.INVOICE.INVOICE_ID", "FILTER", "WHERE STATUS <> 'CANCELLED'"),
    ("FINANCE.INVOICE.INVOICE_ID", "FINANCE.PAYMENT.INVOICE_ID", "IDENTITY", "INVOICE_ID"),
    ("FINANCE.INVOICE.AMOUNT_INCL_TAX", "FINANCE.PAYMENT.AMOUNT", "IDENTITY", "AMOUNT_INCL_TAX"),
    ("FINANCE.INVOICE.PAID_ON", "FINANCE.PAYMENT.PAID_AT", "TRANSFORMATION", "PAID_ON + 14:00"),
    # order lines feed the order amount
    ("SALES.ORDER_LINE.LINE_AMOUNT", "SALES.ORDERS.GROSS_PRICE", "AGGREGATION", "SUM(LINE_AMOUNT) per ORDER_ID"),
    ("SALES.ORDER_LINE.QUANTITY", "SALES.ORDER_LINE.LINE_AMOUNT", "TRANSFORMATION", "QUANTITY * UNIT_PRICE"),
    ("SALES.ORDER_LINE.UNIT_PRICE", "SALES.ORDER_LINE.LINE_AMOUNT", "TRANSFORMATION", "QUANTITY * UNIT_PRICE"),
    ("PRODUCT.PRODUCT.LIST_PRICE", "SALES.ORDER_LINE.UNIT_PRICE", "IDENTITY", "LIST_PRICE at order time"),
    # leads converted into customers
    ("MARKETING.LEAD.EMAIL", "SALES.CUSTOMER.EMAIL", "IDENTITY", "on conversion (CRM)"),
    ("MARKETING.LEAD.FIRST_NAME", "SALES.CUSTOMER.FIRST_NAME", "IDENTITY", "on conversion (CRM)"),
    ("MARKETING.LEAD.LAST_NAME", "SALES.CUSTOMER.LAST_NAME", "IDENTITY", "on conversion (CRM)"),
]
existing = {e["edgeKey"] for e in rows("LineageEdge")}
new = []
for src, dst, kind, expr in EDGES:
    cs, cd = colid.get("DEMO_H2:" + src), colid.get("DEMO_H2:" + dst)
    if not cs or not cd:
        print("column missing:", src if not cs else dst); continue
    edge_key = cs["columnKey"] + ">" + cd["columnKey"]  # the primary key (audit D-07)
    if edge_key in existing:
        continue
    new.append({"content": {"edgeKey": c(edge_key), "fromAsset": c(cs["asset"]), "fromColumn": c(cs["columnKey"]), "toAsset": c(cd["asset"]), "toColumn": c(cd["columnKey"]),
                            "transformationType": c(kind), "transformation": c(expr), "origin": c("MANUAL"), "confidence": c(100), "active": c(True),
                            "firstSeen": c("2026-09-13T07:50:00"), "lastSeen": c("2026-09-13T07:50:00")}})
print("LineageEdge new:", len(new), call("POST", "/LineageEdge", {"rows": new})[0] if new else "-")

# ------------------------------------------------------------------ access requests and alerts (history)
existing_req = {(r["requester"], r.get("asset"), r.get("dataProduct")) for r in rows("AccessRequest")}
REQUESTS = [  # requester, dbUser, asset, product, purpose, reason, days, requestedAt, status, decidedBy, decidedAt, comment, grantedAt, revokeAt, revokedAt
    ("datascience@corp.example", "DATASCIENCE", "SALES.CUSTOMER_LTV", None, "ML", "Churn model: features from the lifetime value of every customer", 180, "2026-08-20T09:12:00", "GRANTED", "crm-team@corp.example", "2026-08-20T14:02:00", "Approved: no direct identifiers beyond CUSTOMER_ID", "2026-08-20T14:02:10", "2027-02-16T14:02:10", None),
    ("controlling@corp.example", "CONTROLLING", None, "ORDER_TO_CASH", "REPORTING", "Monthly DSO and overdue report for the CFO", 365, "2026-07-02T10:30:00", "GRANTED", "finance-ar@corp.example", "2026-07-02T11:15:00", "Standard controlling access, payment data masked", "2026-07-02T11:15:05", "2027-07-02T11:15:05", None),
    ("audit@corp.example", "AUDIT", "FINANCE.PAYMENT", None, "AUDIT", "External audit of H1 payments (statutory)", 45, "2026-06-10T08:00:00", "EXPIRED", "finance-ar@corp.example", "2026-06-10T09:40:00", "Granted for the audit period only", "2026-06-10T09:40:02", "2026-07-25T09:40:02", "2026-07-25T09:41:00"),
    ("marketing@corp.example", "MARKETING", "SALES.CUSTOMER", None, "ANALYTICS", "Email campaign targeting on the whole customer base", 90, "2026-08-28T16:45:00", "REJECTED", "crm-team@corp.example", "2026-08-29T09:05:00", "Rejected: use MARKETING.LEAD with consent, or request the masked view", None, None, None),
    ("datascience@corp.example", "DATASCIENCE", None, "MARKETING_ATTRIBUTION", "ANALYTICS", "Attribution model per channel", 90, "2026-09-05T11:20:00", "GRANTED", "marketing-ops@corp.example", "2026-09-05T11:50:00", "OK, no personal data in the product", "2026-09-05T11:50:03", "2026-12-04T11:50:03", None),
    ("analyst2@corp.example", "ANALYST2", "PRODUCT.PRODUCT_MARGIN", None, "REPORTING", "Category margin review for the pricing committee", 60, "2026-09-09T14:10:00", "APPROVED", "product-data@corp.example", "2026-09-10T08:30:00", "Approved, grant pending the next run", None, None, None),
]
for req in REQUESTS:
    requester, dbu, asset, product, purpose, reason, days, at, status, by, dat, comment, granted, revoke, revoked = req
    if (requester, aid(asset) if asset else None, product) in existing_req:
        continue
    f = {"requester": requester, "dbUser": dbu, "purpose": purpose, "reason": reason, "durationDays": days, "requestedAt": at, "status": status,
         "decidedBy": by, "decidedAt": dat, "decisionComment": comment}
    if asset:
        f["asset"] = aid(asset)
    if product:
        f["dataProduct"] = product
    for k, v in [("grantedAt", granted), ("revokeAt", revoke), ("revokedAt", revoked)]:
        if v:
            f[k] = v
    print("AccessRequest", requester, asset or product, call("POST", "/AccessRequest", {"rows": [{"content": {k: c(v) for k, v in f.items()}}]})[0])

existing_alerts = {a["title"] for a in rows("Alert")}
ALERTS = [  # kind, severity, asset, column suffix, title, message, recipients, status, createdAt, ackBy
    ("SCHEMA_CHANGE", "WARNING", "MARKETING.LEAD", None, "New column on MARKETING.LEAD: CONSENT_MARKETING",
     "The nightly scan found a new column CONSENT_MARKETING (BOOLEAN) on MARKETING.LEAD. Downstream: MARKETING.CAMPAIGN_PERFORMANCE (marketing-ops@corp.example).",
     "marketing-ops@corp.example, ines.nguyen@corp.example", "ACKNOWLEDGED", "2026-09-02T06:41:00", "ines.nguyen@corp.example"),
    ("DRIFT", "WARNING", "PRODUCT.INVENTORY", "ON_HAND", "Drift on PRODUCT.INVENTORY.ON_HAND: max 899 → 12 480",
     "Data drift on PRODUCT.INVENTORY.ON_HAND: maximum 899 → 12 480, mean 448 → 2 105 (profile of 2026-09-06). Downstream: none registered.",
     "", "ACKNOWLEDGED", "2026-09-06T06:35:00", "paul.martin@corp.example"),
    ("TYPE_CHANGE", "CRITICAL", "FINANCE.INVOICE", "AMOUNT_INCL_TAX", "Type change on FINANCE.INVOICE.AMOUNT_INCL_TAX: DECIMAL → STRING",
     "Column FINANCE.INVOICE.AMOUNT_INCL_TAX changed from DECIMAL to STRING. Impacted downstream: FINANCE.PAYMENT.AMOUNT (finance-ar@corp.example), data product Order to cash.",
     "finance-ar@corp.example, luc.rossi@corp.example", "ACKNOWLEDGED", "2026-08-19T06:33:00", "luc.rossi@corp.example"),
    ("DRIFT", "WARNING", "MARKETING.LEAD", "EMAIL", "Drift on MARKETING.LEAD.EMAIL: null rate 16.7% → 41.2%",
     "Data drift on MARKETING.LEAD.EMAIL: null rate 16.7% → 41.2% (profile of 2026-08-27). Downstream: SALES.CUSTOMER.EMAIL (crm-team@corp.example).",
     "marketing-ops@corp.example, crm-team@corp.example", "SENT", "2026-08-27T06:38:00", None),
    ("SCHEMA_CHANGE", "INFO", "REFERENCE.COUNTRY", None, "New table REFERENCE.COUNTRY discovered",
     "The scan of DEMO_H2 registered a new table REFERENCE.COUNTRY (12 rows). No owner yet.", "", "ACKNOWLEDGED", "2026-08-12T06:30:00", "sophie.dubois@corp.example"),
]
for kind, sev, asset, col, title, msg, rec, status, at, ack in ALERTS:
    if title in existing_alerts or asset not in assets:
        continue
    f = {"kind": kind, "severity": sev, "asset": aid(asset), "title": title, "message": msg, "status": status, "createdAt": at, "sentAt": at}
    if rec:
        f["recipients"] = rec
    if col and colid.get(f"DEMO_H2:{asset}.{col}"):
        f["column"] = colid[f"DEMO_H2:{asset}.{col}"]["columnKey"]
    # the primary key (audit D-07): kind|subject|occurrence, the subject being the column, else the asset (CatalogKeys.alertKey)
    f["alertKey"] = f"{kind}|{f.get('column') or f['asset']}|{at}"
    if ack:
        f["acknowledgedBy"] = ack
        f["acknowledgedAt"] = at[:11] + "09:15:00"
    print("Alert", title[:50], call("POST", "/Alert", {"rows": [{"content": {k: c(v) for k, v in f.items()}}]})[0])
print("done")
