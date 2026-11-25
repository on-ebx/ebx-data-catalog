#!/usr/bin/env python3
"""More OpenLineage RunEvents for the extended demo warehouse (run after seed_more.py):

  * a dbt run that builds the four new views (COMPLETE events with column lineage: the MANUAL edges
    written by seed_more.py are confirmed and now carry a job and a run);
  * a failed dbt run of the product margin model (START + FAIL with an errorMessage facet);
  * two Airflow loads from systems the catalog has never scanned: Salesforce leads -> MARKETING.LEAD
    and the PIM -> PRODUCT.PRODUCT (new Sources and upstream assets appear automatically);
  * two Power BI refreshes: the marketing dashboard (new) and the revenue dashboard (now also fed by
    FINANCE.MONTHLY_REVENUE).
Usage: openlineage_more.py [--dry-run]"""
import os, json, sys, base64, urllib.request, uuid, datetime

URL = "http://localhost:8080/ebx-data-catalog/rest/v1/openlineage"
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
NS = "h2://localhost:9092/catalogdemo"
DBT = "https://github.com/OpenLineage/OpenLineage/tree/1.20.0/integration/dbt"
AIRFLOW = "https://github.com/OpenLineage/OpenLineage/tree/1.20.0/integration/airflow"
PBI = "https://example.com/powerbi-openlineage"
now = datetime.datetime.now(datetime.timezone.utc)
iso = lambda t: t.isoformat().replace("+00:00", "Z")


def infield(table, field, subtype, description, ns=NS):
    return {"namespace": ns, "name": table, "field": field,
            "transformations": [{"type": "DIRECT" if subtype == "IDENTITY" else "INDIRECT", "subtype": subtype, "description": description}]}


def lineage(spec):
    """spec: {outputField: [(table, field, subtype, description), ...]}"""
    return {"fields": {out: {"inputFields": [infield(*i) for i in ins]} for out, ins in spec.items()}}


def dbt_event(kind, when, run_id, model, description, inputs, output, col_lineage, error=None):
    ev = {"eventType": kind, "eventTime": iso(when), "producer": DBT, "schemaURL": "https://openlineage.io/spec/2-0-2/OpenLineage.json#/$defs/RunEvent",
          "run": {"runId": run_id},
          "job": {"namespace": "dbt://catalogdemo", "name": "model.catalogdemo." + model,
                  "facets": {"documentation": {"description": description},
                             "sourceCodeLocation": {"type": "git", "url": "https://git.example.com/analytics/dbt/models/%s.sql" % model.replace("_", "/", 1)},
                             "jobType": {"integration": "DBT", "jobType": "MODEL", "processingType": "BATCH"}}},
          "inputs": [{"namespace": NS, "name": i} for i in inputs],
          "outputs": [{"namespace": NS, "name": output, "facets": {"columnLineage": col_lineage}}] if kind == "COMPLETE" else []}
    if error:
        ev["run"]["facets"] = {"errorMessage": {"message": error, "programmingLanguage": "SQL"}}
    return ev


events = []
# ---- nightly dbt run, 06:10 today
run = str(uuid.uuid4())
t0 = now.replace(hour=6, minute=10, second=0, microsecond=0)
events.append(dbt_event("START", t0, run, "finance_monthly_revenue", "Net revenue per month, country and currency", ["FINANCE.REVENUE"], "FINANCE.MONTHLY_REVENUE", None))
events.append(dbt_event("COMPLETE", t0 + datetime.timedelta(seconds=38), run, "finance_monthly_revenue", "Net revenue per month, country and currency",
                        ["FINANCE.REVENUE"], "FINANCE.MONTHLY_REVENUE", lineage({
                            "REVENUE_MONTH": [("FINANCE.REVENUE", "ORDER_DATE", "TRANSFORMATION", "FORMATDATETIME(ORDER_DATE, 'yyyy-MM')")],
                            "COUNTRY": [("FINANCE.REVENUE", "COUNTRY", "IDENTITY", "COUNTRY (group by)")],
                            "CURRENCY": [("FINANCE.REVENUE", "CURRENCY", "IDENTITY", "CURRENCY (group by)")],
                            "ORDER_COUNT": [("FINANCE.REVENUE", "ORDER_ID", "AGGREGATION", "COUNT(*)")],
                            "NET_REVENUE": [("FINANCE.REVENUE", "NET_REVENUE", "AGGREGATION", "SUM(NET_REVENUE)")],
                            "AVG_ORDER_VALUE": [("FINANCE.REVENUE", "NET_REVENUE", "AGGREGATION", "AVG(NET_REVENUE)")]})))
run2 = str(uuid.uuid4())
events.append(dbt_event("COMPLETE", t0 + datetime.timedelta(seconds=71), run2, "sales_customer_ltv", "Lifetime value per customer", ["SALES.CUSTOMER", "SALES.ORDERS"], "SALES.CUSTOMER_LTV", lineage({
    "CUSTOMER_ID": [("SALES.CUSTOMER", "CUSTOMER_ID", "IDENTITY", "CUSTOMER_ID")],
    "SEGMENT": [("SALES.CUSTOMER", "SEGMENT", "IDENTITY", "SEGMENT")],
    "COUNTRY": [("SALES.CUSTOMER", "COUNTRY", "IDENTITY", "COUNTRY")],
    "ORDER_COUNT": [("SALES.ORDERS", "ORDER_ID", "AGGREGATION", "COUNT(O.ORDER_ID) WHERE O.STATUS <> 'CANCELLED'")],
    "LIFETIME_VALUE": [("SALES.ORDERS", "GROSS_PRICE", "AGGREGATION", "SUM(GROSS_PRICE - COALESCE(DISCOUNT, 0))"), ("SALES.ORDERS", "DISCOUNT", "AGGREGATION", "SUM(GROSS_PRICE - COALESCE(DISCOUNT, 0))")],
    "FIRST_ORDER_DATE": [("SALES.ORDERS", "ORDER_DATE", "AGGREGATION", "MIN(ORDER_DATE)")],
    "LAST_ORDER_DATE": [("SALES.ORDERS", "ORDER_DATE", "AGGREGATION", "MAX(ORDER_DATE)")]})))
run3 = str(uuid.uuid4())
events.append(dbt_event("COMPLETE", t0 + datetime.timedelta(seconds=95), run3, "marketing_campaign_performance", "Leads, conversions and cost per lead per campaign",
                        ["MARKETING.CAMPAIGN", "MARKETING.LEAD"], "MARKETING.CAMPAIGN_PERFORMANCE", lineage({
    "CAMPAIGN_ID": [("MARKETING.CAMPAIGN", "CAMPAIGN_ID", "IDENTITY", "CAMPAIGN_ID")],
    "NAME": [("MARKETING.CAMPAIGN", "NAME", "IDENTITY", "NAME")],
    "CHANNEL": [("MARKETING.CAMPAIGN", "CHANNEL", "IDENTITY", "CHANNEL")],
    "BUDGET": [("MARKETING.CAMPAIGN", "BUDGET", "IDENTITY", "BUDGET")],
    "LEAD_COUNT": [("MARKETING.LEAD", "LEAD_ID", "AGGREGATION", "COUNT(L.LEAD_ID)")],
    "CONVERSIONS": [("MARKETING.LEAD", "STATUS", "AGGREGATION", "SUM(CASE WHEN L.STATUS = 'CONVERTED' THEN 1 ELSE 0 END)")],
    "COST_PER_LEAD": [("MARKETING.CAMPAIGN", "BUDGET", "TRANSFORMATION", "BUDGET / COUNT(L.LEAD_ID)"), ("MARKETING.LEAD", "LEAD_ID", "TRANSFORMATION", "BUDGET / COUNT(L.LEAD_ID)")]})))
# ---- product margin: failed this morning
run4 = str(uuid.uuid4())
events.append(dbt_event("START", t0 + datetime.timedelta(seconds=120), run4, "product_margin", "Unit margin and margin rate per product", ["PRODUCT.PRODUCT", "PRODUCT.SUPPLIER"], "PRODUCT.PRODUCT_MARGIN", None))
events.append(dbt_event("FAIL", t0 + datetime.timedelta(seconds=124), run4, "product_margin", "Unit margin and margin rate per product", ["PRODUCT.PRODUCT", "PRODUCT.SUPPLIER"], "PRODUCT.PRODUCT_MARGIN", None,
                        error="Database Error in model product_margin: Division by zero: LIST_PRICE = 0 for SKU-00170 (relation PRODUCT.PRODUCT_MARGIN not refreshed)"))

# ---- Airflow: Salesforce leads -> MARKETING.LEAD (a source the catalog never scanned)
SF = "salesforce://eu-prod"
t1 = now.replace(hour=5, minute=30, second=0, microsecond=0)
events.append({
    "eventType": "COMPLETE", "eventTime": iso(t1 + datetime.timedelta(minutes=4)), "producer": AIRFLOW, "run": {"runId": str(uuid.uuid4())},
    "job": {"namespace": "airflow://prod", "name": "crm_to_warehouse.load_leads",
            "facets": {"documentation": {"description": "Nightly copy of Salesforce leads into the warehouse (Airflow DAG crm_to_warehouse)"},
                       "sourceCodeLocation": {"type": "git", "url": "https://git.example.com/data-platform/airflow/dags/crm_to_warehouse.py"},
                       "jobType": {"integration": "AIRFLOW", "jobType": "TASK", "processingType": "BATCH"}}},
    "inputs": [{"namespace": SF, "name": "Lead", "facets": {"schema": {"fields": [
        {"name": "Id", "type": "id"}, {"name": "FirstName", "type": "string"}, {"name": "LastName", "type": "string"}, {"name": "Email", "type": "email"},
        {"name": "Phone", "type": "phone"}, {"name": "Company", "type": "string"}, {"name": "Country", "type": "picklist"}, {"name": "Campaign__c", "type": "reference"},
        {"name": "Rating", "type": "picklist"}, {"name": "Status", "type": "picklist"}, {"name": "HasOptedOutOfEmail", "type": "boolean"}, {"name": "CreatedDate", "type": "datetime"}]}}}],
    "outputs": [{"namespace": NS, "name": "MARKETING.LEAD", "facets": {"columnLineage": lineage({
        "LEAD_ID": [("Lead", "Id", "TRANSFORMATION", "sequence mapped from Salesforce Id", SF)],
        "FIRST_NAME": [("Lead", "FirstName", "IDENTITY", "FirstName", SF)],
        "LAST_NAME": [("Lead", "LastName", "IDENTITY", "LastName", SF)],
        "EMAIL": [("Lead", "Email", "IDENTITY", "Email (lower-cased)", SF)],
        "PHONE": [("Lead", "Phone", "TRANSFORMATION", "E.164 normalisation", SF)],
        "COMPANY": [("Lead", "Company", "IDENTITY", "Company", SF)],
        "COUNTRY": [("Lead", "Country", "TRANSFORMATION", "ISO2 from picklist label", SF)],
        "CAMPAIGN_ID": [("Lead", "Campaign__c", "TRANSFORMATION", "lookup MARKETING.CAMPAIGN by Salesforce campaign id", SF)],
        "SCORE": [("Lead", "Rating", "TRANSFORMATION", "Hot=90, Warm=60, Cold=20", SF)],
        "STATUS": [("Lead", "Status", "IDENTITY", "Status", SF)],
        "CONSENT_MARKETING": [("Lead", "HasOptedOutOfEmail", "TRANSFORMATION", "NOT HasOptedOutOfEmail", SF)],
        "CREATED_AT": [("Lead", "CreatedDate", "IDENTITY", "CreatedDate", SF)]})}}]})

# ---- Airflow: PIM -> PRODUCT.PRODUCT
PIM = "pim://akeneo-prod"
events.append({
    "eventType": "COMPLETE", "eventTime": iso(t1 + datetime.timedelta(minutes=9)), "producer": AIRFLOW, "run": {"runId": str(uuid.uuid4())},
    "job": {"namespace": "airflow://prod", "name": "pim_to_warehouse.load_products",
            "facets": {"documentation": {"description": "Nightly product export from the PIM (Akeneo) into the warehouse"},
                       "sourceCodeLocation": {"type": "git", "url": "https://git.example.com/data-platform/airflow/dags/pim_to_warehouse.py"},
                       "jobType": {"integration": "AIRFLOW", "jobType": "TASK", "processingType": "BATCH"}}},
    "inputs": [{"namespace": PIM, "name": "products", "facets": {"schema": {"fields": [
        {"name": "identifier", "type": "string"}, {"name": "label_en", "type": "string"}, {"name": "family", "type": "string"}, {"name": "brand", "type": "string"},
        {"name": "supplier_code", "type": "string"}, {"name": "price_eur", "type": "decimal"}, {"name": "ean", "type": "string"}, {"name": "enabled", "type": "boolean"}]}}}],
    "outputs": [{"namespace": NS, "name": "PRODUCT.PRODUCT", "facets": {"columnLineage": lineage({
        "SKU": [("products", "identifier", "IDENTITY", "identifier", PIM)],
        "NAME": [("products", "label_en", "IDENTITY", "label_en", PIM)],
        "CATEGORY": [("products", "family", "TRANSFORMATION", "family code upper-cased", PIM)],
        "BRAND": [("products", "brand", "IDENTITY", "brand", PIM)],
        "SUPPLIER_ID": [("products", "supplier_code", "TRANSFORMATION", "lookup PRODUCT.SUPPLIER by ERP code", PIM)],
        "LIST_PRICE": [("products", "price_eur", "IDENTITY", "price_eur", PIM)],
        "EAN": [("products", "ean", "IDENTITY", "ean", PIM)],
        "ACTIVE": [("products", "enabled", "IDENTITY", "enabled", PIM)]})}}]})

# ---- Power BI refreshes
t2 = now.replace(hour=6, minute=45, second=0, microsecond=0)
events.append({
    "eventType": "COMPLETE", "eventTime": iso(t2), "producer": PBI, "run": {"runId": str(uuid.uuid4())},
    "job": {"namespace": "powerbi://marketing-workspace", "name": "refresh.MarketingDashboard",
            "facets": {"documentation": {"description": "Weekly marketing review report"}}},
    "inputs": [{"namespace": NS, "name": "MARKETING.CAMPAIGN_PERFORMANCE"}],
    "outputs": [{"namespace": "powerbi://marketing-workspace", "name": "Marketing dashboard",
                 "facets": {"schema": {"fields": [{"name": "Cost per lead", "type": "decimal"}, {"name": "Conversions", "type": "integer"}, {"name": "Channel", "type": "string"}]},
                            "columnLineage": lineage({
                                "Cost per lead": [("MARKETING.CAMPAIGN_PERFORMANCE", "COST_PER_LEAD", "AGGREGATION", "AVG(COST_PER_LEAD) by channel")],
                                "Conversions": [("MARKETING.CAMPAIGN_PERFORMANCE", "CONVERSIONS", "AGGREGATION", "SUM(CONVERSIONS) by channel")],
                                "Channel": [("MARKETING.CAMPAIGN_PERFORMANCE", "CHANNEL", "IDENTITY", "CHANNEL")]})}}]})
events.append({
    "eventType": "COMPLETE", "eventTime": iso(t2 + datetime.timedelta(minutes=3)), "producer": PBI, "run": {"runId": str(uuid.uuid4())},
    "job": {"namespace": "powerbi://finance-workspace", "name": "refresh.RevenueDashboard"},
    "inputs": [{"namespace": NS, "name": "FINANCE.REVENUE"}, {"namespace": NS, "name": "FINANCE.MONTHLY_REVENUE"}],
    "outputs": [{"namespace": "powerbi://finance-workspace", "name": "Revenue dashboard",
                 "facets": {"schema": {"fields": [{"name": "Net revenue", "type": "decimal"}, {"name": "Month", "type": "date"}, {"name": "Country", "type": "string"}]},
                            "columnLineage": lineage({
                                "Net revenue": [("FINANCE.MONTHLY_REVENUE", "NET_REVENUE", "AGGREGATION", "SUM(NET_REVENUE) by month")],
                                "Month": [("FINANCE.MONTHLY_REVENUE", "REVENUE_MONTH", "IDENTITY", "REVENUE_MONTH")],
                                "Country": [("FINANCE.MONTHLY_REVENUE", "COUNTRY", "IDENTITY", "COUNTRY")]})}}]})

dry = "--dry-run" in sys.argv
req = urllib.request.Request(URL + ("?dryRun=true" if dry else ""), method="POST", data=json.dumps(events).encode(),
                             headers={"Authorization": AUTH, "Content-Type": "application/json"})
try:
    with urllib.request.urlopen(req, timeout=120) as r:
        print(r.status, json.dumps(json.loads(r.read()), indent=2, ensure_ascii=False)[:3000])
except urllib.error.HTTPError as e:
    print(e.code, e.read().decode()[:2000])
