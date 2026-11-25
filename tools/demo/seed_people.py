#!/usr/bin/env python3
"""The people behind the demo's owners, stewards and technical experts (lot 17), through Data Services.

Every responsibility of the catalog points to a Person since lot 17, so this runs before any script
that writes an owner (install_demo.sh step 2). Idempotent: creates the missing people and refreshes the
name, kind, team, e-mail and EBX profile of the listed ones (the module's startup migration may have
created them first with a derived name).

What the demo shows with these profiles:
  * crm-team (owner of SALES.CUSTOMER, CUSTOMER_360...) acts through the EBX role Steward: its access
    requests are offered to that role;
  * data-office (owner of the reference data and the glossary) is the governance office: administrators;
  * everybody else has no EBX access: their access requests and tag reviews go to the governance profile,
    recorded on their behalf, and the owners are told by an alert (or get a signed approval link when
    GovernanceSettings.externalApprovalLinks is on).

Environment: EBX_URL (default http://localhost:8080), EBX_AUTH (default admin:admin).
"""
import base64, json, os, sys, urllib.parse, urllib.request

EBX = os.environ.get("EBX_URL", "http://localhost:8080")
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
B = EBX + "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"

# code, name, kind, team, EBX profile (None = no EBX access)
PEOPLE = [
    ("crm-team@corp.example", "CRM team", "TEAM", "Sales operations", "RSteward"),
    ("data-office@corp.example", "Data office", "TEAM", "Data governance", "Badministrator"),
    ("sales-ops@corp.example", "Sales operations", "TEAM", "Sales", None),
    ("finance-bi@corp.example", "Finance BI", "TEAM", "Finance", None),
    ("finance-ar@corp.example", "Accounts receivable", "TEAM", "Finance", None),
    ("finance-controlling@corp.example", "Financial controlling", "TEAM", "Finance", None),
    ("controlling@corp.example", "Controlling", "TEAM", "Finance", None),
    ("hr-data@corp.example", "HR data", "TEAM", "Human resources", None),
    ("product-data@corp.example", "Product data", "TEAM", "Product", None),
    ("purchasing@corp.example", "Purchasing", "TEAM", "Procurement", None),
    ("marketing-ops@corp.example", "Marketing operations", "TEAM", "Marketing", None),
    ("marketing@corp.example", "Marketing", "TEAM", "Marketing", None),
    ("datascience@corp.example", "Data science", "TEAM", "Analytics", None),
    ("data-platform@corp.example", "Data platform", "TEAM", "IT", None),
    ("audit@corp.example", "Internal audit", "TEAM", "Audit", None),
    ("dpo@corp.example", "Data protection officer", "PERSON", "Legal", None),
    ("party-data@corp.example", "Party data", "TEAM", "Master data", None),
    ("material-master@corp.example", "Material master", "TEAM", "Master data", None),
    ("travel-services@corp.example", "Travel services", "TEAM", "General services", None),
    ("retail-network@corp.example", "Retail network", "TEAM", "Retail", None),
    ("regulatory-affairs@corp.example", "Regulatory affairs", "TEAM", "Quality and regulatory", None),
    ("marie.martin@corp.example", "Marie Martin", "PERSON", "Customer data", None),
    ("sophie.dubois@corp.example", "Sophie Dubois", "PERSON", "Finance data", None),
    ("anna.schmidt@corp.example", "Anna Schmidt", "PERSON", "HR data", None),
    ("ines.nguyen@corp.example", "Ines Nguyen", "PERSON", "Product and marketing data", None),
    ("jean.bernard@corp.example", "Jean Bernard", "PERSON", "Data engineering", None),
    ("luc.rossi@corp.example", "Luc Rossi", "PERSON", "BI engineering", None),
    ("karim.garcia@corp.example", "Karim Garcia", "PERSON", "HR systems", None),
    ("paul.martin@corp.example", "Paul Martin", "PERSON", "ERP integration", None),
    ("analyst2@corp.example", "Analyst 2", "PERSON", "Analytics", None),
]


def call(method, path, body=None):
    request = urllib.request.Request(B + path, method=method, headers={"Authorization": AUTH, "Content-Type": "application/json"},
                                     data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            raw = response.read().decode()
            return response.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode()[:400]


def content(fields):
    return {"content": {k: {"content": v} for k, v in fields.items()}}


def ensure(people):
    """Creates or refreshes [(code, name, kind, team, profile)]; returns (created, updated, failed)."""
    created = updated = failed = 0
    for code, name, kind, team, profile in people:
        fields = {"displayName": name, "kind": kind, "organisation": team, "email": code if "@" in code else None, "ebxProfile": profile, "active": True}
        status, _ = call("GET", "/Person/" + urllib.parse.quote(code, safe=""))
        if status == 200:
            status, answer = call("PUT", "/Person/" + urllib.parse.quote(code, safe=""), content(fields))
            ok = status == 204
            updated += ok
        else:
            status, answer = call("POST", "/Person", {"rows": [content(dict(fields, code=code))]})
            ok = status in (200, 201)
            created += ok
        if not ok:
            failed += 1
            print("Person", code, status, answer, file=sys.stderr)
    return created, updated, failed


if __name__ == "__main__":
    status, answer = call("GET", "/Person?pageSize=3")
    if status != 200:
        sys.exit("The Person table is not reachable (%s): restart EBX after installing the lot 17 build of ebx-data-catalog. %s" % (status, answer))
    c, u, f = ensure(PEOPLE)
    print("People: %d created, %d refreshed, %d failed" % (c, u, f))
    sys.exit(1 if f else 0)
