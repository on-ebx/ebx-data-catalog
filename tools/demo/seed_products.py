#!/usr/bin/env python3
"""Demo data products and glossary terms for the marketplace, through Data Services. Idempotent."""
import os, json, base64, urllib.request

B = "http://localhost:8080/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
A = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()


def call(m, p, body=None):
    r = urllib.request.Request(B + p, method=m, headers={"Authorization": A, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=30) as x:
            return x.status, x.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:300]


# audit D-07: a data product lists its assets by their key (source:qualifiedName), the Asset primary key
assets = {r["content"]["qualifiedName"]["content"]: r["content"]["assetKey"]["content"] for r in json.loads(call("GET", "/Asset?pageSize=500")[1])["rows"]}
asset_ids = lambda *names: [{"content": assets[n]} for n in names if n in assets]

TERMS = [
    ("CUSTOMER", "Customer", "A person or organisation that placed at least one order on the web shop.", ["client", "account", "buyer", "consumer"], "CUSTOMER"),
    ("NET_REVENUE", "Net revenue", "Gross order amount minus the discount applied; excludes cancelled orders.", ["revenue", "CA", "chiffre d'affaires", "turnover", "sales"], "FINANCE"),
    ("ORDER", "Order", "A purchase confirmed by a customer, identified by its order id.", ["commande", "purchase", "basket"], "SALES"),
    ("EMPLOYEE", "Employee", "A person under contract with the company.", ["staff", "salarié", "collaborateur", "headcount"], "HR"),
]
for code, label, definition, synonyms, domain in TERMS:
    body = {"content": {"code": {"content": code}, "label": {"content": label}, "definition": {"content": definition},
                        "synonyms": {"content": [{"content": s} for s in synonyms]}, "domain": {"content": domain}, "status": {"content": "APPROVED"},
                        "owner": {"content": "data-office@corp.example"}}}
    s, _ = call("GET", "/GlossaryTerm/" + code)
    print("GlossaryTerm", code, call("PUT" if s == 200 else "POST", "/GlossaryTerm/" + code if s == 200 else "/GlossaryTerm", body if s == 200 else {"rows": [body]})[0])

# link the glossary terms to columns
columns = json.loads(call("GET", "/Column?pageSize=500")[1])["rows"]
links = {"SALES.CUSTOMER.CUSTOMER_ID": "CUSTOMER", "SALES.ORDERS.CUSTOMER_ID": "CUSTOMER", "FINANCE.REVENUE.NET_REVENUE": "NET_REVENUE",
         "SALES.ORDERS.ORDER_ID": "ORDER", "FINANCE.REVENUE.ORDER_ID": "ORDER", "HR.EMPLOYEE.EMP_ID": "EMPLOYEE"}
for c in columns:
    key = (c["content"].get("columnKey") or {}).get("content", "")
    for suffix, term in links.items():
        if key.endswith(suffix) and not (c["content"].get("glossaryTerm") or {}).get("content"):
            # the column key is the primary key: sent in the body, never in the URL (it can hold slashes)
            print("link", key, "->", term, call("POST", "/Column?updateOrInsert=true", {"rows": [{"content": {"columnKey": {"content": key}, "glossaryTerm": {"content": term}}}]})[0])

PRODUCTS = [
    ("CUSTOMER_360", "Customer 360", "Everything the company knows about a customer: identity, contact channels, segment and order history. Personal data: access on request.",
     "CUSTOMER", "crm-team@corp.example", "jean.bernard@corp.example", ["SALES.CUSTOMER", "SALES.ORDERS"], "HOURLY", "Replicated from the CRM and the e-shop every hour", "PUBLISHED"),
    ("REVENUE_KPI", "Revenue KPIs", "Net revenue per order, country and segment, ready for finance dashboards. The source of truth for monthly reporting.",
     "FINANCE", "finance-bi@corp.example", "luc.rossi@corp.example", ["FINANCE.REVENUE"], "DAILY", "Available by 07:00 every working day", "PUBLISHED"),
    ("HEADCOUNT", "Headcount", "Employees per department with hiring dates. Salaries are restricted and not part of this product.",
     "HR", "hr-data@corp.example", "karim.garcia@corp.example", ["HR.EMPLOYEE"], "DAILY", "Payroll extract, nightly", "DRAFT"),
]
for code, name, desc, domain, owner, expert, members, refresh, sla, status in PRODUCTS:
    body = {"content": {"code": {"content": code}, "name": {"content": name}, "description": {"content": desc}, "domain": {"content": domain},
                        "owner": {"content": owner}, "technicalExpert": {"content": expert}, "assets": {"content": asset_ids(*members)},
                        "refreshFrequency": {"content": refresh}, "slaDescription": {"content": sla}, "status": {"content": status},
                        "lastRefreshedAt": {"content": "2026-09-12T07:00:00"}}}
    s, _ = call("GET", "/DataProduct/" + code)
    print("DataProduct", code, call("PUT" if s == 200 else "POST", "/DataProduct/" + code if s == 200 else "/DataProduct", body if s == 200 else {"rows": [body]})[0])

# popularity figures the usage flow would bring on a real platform
for qn, reads in [("SALES.CUSTOMER", 1840), ("SALES.ORDERS", 4210), ("FINANCE.REVENUE", 9650), ("HR.EMPLOYEE", 120)]:
    if qn in assets:
        print("reads", qn, call("PUT", "/Asset/" + assets[qn], {"content": {"queryCount30d": {"content": reads}, "businessName": {"content": {"SALES.CUSTOMER": "Customers", "SALES.ORDERS": "Orders", "FINANCE.REVENUE": "Net revenue per order", "HR.EMPLOYEE": "Employees"}[qn]}, "lastRefreshedAt": {"content": "2026-09-12T07:00:00"}}})[0])
