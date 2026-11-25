#!/usr/bin/env python3
"""Describes the master data governed by this ON EBX instance in the Data catalog, as sample data.

The demo warehouse (DEMO_H2) shows what the catalog does with a database it scans; this script shows
the same catalog describing the MDM platform it runs on. Through Data Services, idempotent:

  * four more domains (parties, locations, governance, medical devices) and an EBX-aware description
    and owner on every domain, mapped to the seven domains of the BusinessMetadata dataset
    (Governance dataspace);
  * a source EBX_TEST (platform EBX) with one asset per business table of the functional dataspaces
    (parties, products, locations, reference data, governance, organisation, supervision) - technical
    cross-reference tables, matching (MDS) datasets and add-on metadata are left out;
  * the columns of every asset, read from the table's own metamodel (Data Services
    `includeMetamodel=true`): type, primary key, mandatory, label and documentation of the data model,
    personal-data tags on the person tables, IBANs, e-mails and phones;
  * the row count of every table (`:count`), the documentation of the model where it has one, and
    hand-written descriptions on the flagship tables;
  * glossary terms of the MDM domains linked to the matching columns;
  * data products (company 360, material master, store network, ISO code lists, EUDAMED registry,
    GDPR register);
  * lineage: the cross-dataset foreign keys of the models (origin PLATFORM) and the publication of the
    ISO code lists from EBX to the warehouse's REFERENCE schema (job with orchestrator EBX);
  * a small history of access requests and alerts in final states (nothing is launched).

The inventory written here is the same the EBX connector's `catalog` operation produces (same keys:
`<dataspace>/<dataset><tablePath>`, `source:qualifiedName`, `assetKey.<pathInRecord>`), so the two
coexist: demo/seed_publication.py attaches the source to the `EBX` connector, after which the scan,
profile, sample and lineage flows refresh it from the live models while this script keeps the
descriptions, owners, glossary and products. Re-running it refreshes counts, descriptions and tags
and adds what is missing; it never deletes.

Environment: EBX_URL (default http://localhost:8080), EBX_AUTH (default admin:admin).
"""
import base64, hashlib, json, os, sys, urllib.parse, urllib.request

EBX = os.environ.get("EBX_URL", "http://localhost:8080")
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
V = EBX + "/ebx-dataservices/rest/data/v1/"
B = V + "BDataCatalog/DataCatalog/root"
SOURCE = "EBX_TEST"
NOW = "2026-09-13T14:00:00"
QUIET = "--quiet" in sys.argv


def call(m, url, body=None):
    r = urllib.request.Request(url, method=m, headers={"Authorization": AUTH, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=120) as x:
            raw = x.read().decode()
            return x.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


def cat(m, p, body=None):
    return call(m, B + p, body)


def rows(table):
    s, d = cat("GET", f"/{table}?pageSize=10000")
    if s != 200:
        sys.exit(f"GET {table}: {s} {d}")
    return [{k: v.get("content") for k, v in r["content"].items()} for r in d["rows"]]


def c(v):
    if isinstance(v, list):
        return {"content": [{"content": x} for x in v]}
    return {"content": v}


def body(fields):
    return {"content": {k: c(v) for k, v in fields.items() if v is not None}}


def upsert(table, key, fields):
    s, _ = cat("GET", f"/{table}/{key}")
    if s == 200:
        return "PUT", cat("PUT", f"/{table}/{key}", body(fields))[0]
    return "POST", cat("POST", f"/{table}", {"rows": [body(fields)]})[0]


def log(*a):
    if not QUIET:
        print(*a)


def pseudo(name, lo, hi):
    """Deterministic 'popularity' figure from a name."""
    h = int(hashlib.md5(name.encode()).hexdigest()[:6], 16)
    return lo + h % (hi - lo)


# ------------------------------------------------------------------ people (fictional, corp.example)
OFFICE, SOPHIE = "data-office@corp.example", "sophie.dubois@corp.example"
PARTY_TEAM, MARIE, JEAN = "party-data@corp.example", "marie.martin@corp.example", "jean.bernard@corp.example"
MATERIAL_TEAM, INES, PAUL = "material-master@corp.example", "ines.nguyen@corp.example", "paul.martin@corp.example"
HR_TEAM, ANNA, KARIM = "hr-data@corp.example", "anna.schmidt@corp.example", "karim.garcia@corp.example"
CRM_TEAM = "crm-team@corp.example"
RETAIL, TRAVEL = "retail-network@corp.example", "travel-services@corp.example"
REGULATORY, DPO, PLATFORM = "regulatory-affairs@corp.example", "dpo@corp.example", "data-platform@corp.example"
CONTROLLING, PRODUCT_TEAM = "finance-controlling@corp.example", "product-data@corp.example"

# ------------------------------------------------------------------ domains
# (code, label, description, owner, displayOrder). Existing demo domains get an EBX-aware description
# and an owner; the four new ones cover what the warehouse demo has no equivalent for. The mapping
# to the BusinessMetadata domains of the Governance dataspace (HR, Business Development & Corporate
# Strategy, IT, Marketing, Sales, Common, Finance) is spelled out where one exists.
DOMAINS = [
    ("CUSTOMER", "Customer", "Everything describing who buys from us. In ON EBX: the B2C customers (households, people, addresses, "
     "cross-references to the source systems) and the customer accounts; in the warehouse: SALES.CUSTOMER and its lifetime value. "
     "Business domain 'Sales' of the BusinessMetadata dataset.", CRM_TEAM, 10),
    ("SALES", "Sales", "Orders, order lines and their lifecycle from basket to shipment (warehouse). The sales network itself - stores, "
     "channels, sales organisations - is governed in ON EBX under the Locations domain. BusinessMetadata domain 'Sales'.", "sales-ops@corp.example", 20),
    ("FINANCE", "Finance", "Revenue, invoicing, payments and the figures reported to the board (warehouse); the chart of accounts and "
     "the ISO currencies are governed in ON EBX. BusinessMetadata domain 'Finance'.", "finance-bi@corp.example", 30),
    ("PRODUCT", "Product & supply", "What we sell and buy. In ON EBX: the burger products (product lines, ingredients, menus) and the "
     "SAP-style material master (MARA and its plant, sales, valuation views, prices, documents, gas and regulatory data); "
     "in the warehouse: PRODUCT.PRODUCT, suppliers and stock.", PRODUCT_TEAM, 40),
    ("MARKETING", "Marketing", "Campaigns, leads and attribution; personal data under marketing consent (warehouse). "
     "BusinessMetadata domain 'Marketing'.", "marketing-ops@corp.example", 50),
    ("HR", "Human resources", "Employees, persons, contracts, assignments and organisation units governed in ON EBX (Employees dataset, "
     "current organisation), plus the payroll extract of the warehouse. Restricted by default. BusinessMetadata domain 'Human Resources'.", HR_TEAM, 60),
    ("PARTY", "Parties & legal entities", "Third parties as legal persons: companies with their identifiers (LEI, registration numbers), "
     "addresses, bank accounts, contacts and relationships, enriched from GLEIF and Wikidata; the legacy legal-entity model. "
     "Golden records are produced by Match and Merge. BusinessMetadata domain 'Business Development & Corporate Strategy'.", PARTY_TEAM, 70),
    ("LOCATION", "Locations & sites", "Physical places we operate or sell from: points of sale (stores, corners, opening hours, ERP "
     "attributes) and the hotel portfolio with its points of interest. Geocoded; countries reference the ISO list.", RETAIL, 80),
    ("REFERENCE", "Reference data", "Shared code lists governed in ON EBX and published to every platform: ISO 3166 countries and "
     "subdivisions, ISO 4217 currencies, ISO 639 languages and locales, GS1 GPC, MSCI GICS, NAICS and NUCC classifications. "
     "The warehouse's REFERENCE schema is a copy. BusinessMetadata domain 'Common'.", OFFICE, 90),
    ("MEDICAL_DEVICES", "Medical devices (EUDAMED)", "The European database on medical devices as loaded from the public open data: "
     "economic operators (manufacturers, authorised representatives, importers), Basic UDI-DI and UDI-DI, certificates and notified-body "
     "applications, four-year review reports. Cross-checked against the regulatory block of the material master.", REGULATORY, 100),
    ("GOVERNANCE", "Data governance & privacy", "The metadata ON EBX keeps about itself and about the information system: business "
     "glossary, organisations, processes and policies (BusinessMetadata), applications, tables, attributes and flows (TechnicalMetadata), "
     "the GDPR register (processing activities, consents, breaches, data-subject requests) and the supervision of workflows and "
     "validation. BusinessMetadata domain 'Information Technology'.", OFFICE, 110),
]

# ------------------------------------------------------------------ inventory
# One entry per (dataspace, dataset): who owns it, how it refreshes, and the tables to describe. A table
# maps to {} (label and documentation come from the model) or to overrides: name, desc, sens
# (PUBLIC/INTERNAL/CONFIDENTIAL/RESTRICTED), tags, pii (apply the personal-data heuristics on the
# columns), reads (queries in 30 days).
T = dict
DATASETS = [
    T(dataspace="Companies", dataset="Companies", domain="PARTY", owner=PARTY_TEAM, steward=MARIE, expert=JEAN, refresh="DAILY",
      sla="Golden records recomputed nightly after the GLEIF and Wikidata enrichment",
      about="Company master (model revision 2): one golden record per company, its identifiers, addresses, bank accounts, contacts and group structure.",
      tables={
          "/root/Companies": T(name="Companies (golden records)", tags=["GOLDEN_SOURCE", "CERTIFIED"], sens="CONFIDENTIAL", reads=5400,
                               desc="One row per company, consolidated by Match and Merge from the CRM and ERP feeds and enriched from GLEIF (LEI, legal form, "
                                    "registration authority) and Wikidata. Identification, legal information, billing (IBAN restricted to finance), lifecycle and "
                                    "a governance block (completeness score, enrichment source). Keyed by Identification/Id."),
          "/root/Role": T(desc="Roles a company plays towards us (customer, supplier, partner, competitor) with validity dates."),
          "/root/CompanyIdentifier": T(desc="Every identifier known for a company (LEI, SIREN, DUNS, VAT, national registration numbers) with its type and issuing authority."),
          "/root/CompanyAddress": T(desc="Postal and site addresses of a company, typed (registered office, billing, delivery), geocoded, with validity dates. Country references the ISO list."),
          "/root/BankAccount": T(sens="CONFIDENTIAL", desc="Bank accounts of a company used for payments and collections: holder, bank, IBAN, BIC, currency, default flag. Read by the payment runs only."),
          "/root/Contact": T(pii=True, desc="Named persons at a company: civility, name, job title, role, e-mail and phones. Personal data (GDPR): purpose limited to the business relationship."),
          "/root/CompanyRelationship": T(desc="Ownership and control links between companies (parent, subsidiary, branch, joint venture) with percentages and validity."),
          "/root/ReferenceData/Site": {}, "/root/ReferenceData/ActivitySector": {}, "/root/ReferenceData/IdentifierType": {},
          "/root/ReferenceData/AddressType": {}, "/root/ReferenceData/ContactRole": {}, "/root/ReferenceData/RelationshipType": {},
          "/root/ReferenceData/NaceCode": T(name="NACE codes (rev. 2)", sens="PUBLIC", desc="Statistical classification of economic activities in the EU, four levels; used for the activity of a company."),
          "/root/ReferenceData/LegalForm": T(name="Legal forms (ISO 20275)", sens="PUBLIC", desc="Entity legal forms per jurisdiction as published by GLEIF (ISO 20275 ELF code list)."),
          "/root/ReferenceData/RegistrationAuthority": T(name="Registration authorities (GLEIF RA list)", sens="PUBLIC", desc="Business registers of the world as listed by GLEIF (RA code list), with jurisdiction and website."),
      }),
    T(dataspace="LegalEntities", dataset="LegalEntities", domain="PARTY", owner=PARTY_TEAM, steward=MARIE, refresh="ON_DEMAND", sla=None,
      about="Legacy legal-entity model of the FastTrack demos: a flat table of companies with revenues, headcount and NAICS codes.",
      tables={
          "/root/LegalEntity": T(name="Legal entities (legacy)", tags=["DEPRECATED"], reads=120,
                                 desc="Legacy list of legal entities with their type, family role, parent, revenues, headcount, ticker and NAICS codes. Superseded by the Companies dataset; kept for the older demo scenarios."),
          "/root/ReferenceData/FamilyRole": {}, "/root/ReferenceData/Type": T(name="Legal entity types"),
      }),
    T(dataspace="Accounts", dataset="Accounts", domain="FINANCE", owner=CONTROLLING, steward=SOPHIE, refresh="MONTHLY", sla="Closed with the monthly accounts",
      about="Chart of accounts: hierarchical account numbers with type, currency and fiscal calendar details.",
      tables={"/root/Account": T(name="Chart of accounts", desc="Hierarchical chart of accounts (number, type, parent and alternate parent) with currency and fiscal-period details. Consolidation reporting reads it."),
              "/root/ReferenceData/Type": T(name="Account types")}),
    T(dataspace="BtoCCustomers", dataset="BtoCCustomers", domain="CUSTOMER", owner=CRM_TEAM, steward=MARIE, expert=JEAN, refresh="HOURLY", sla="Replicated from the CRM every hour",
      about="B2C customer master: households, people and addresses, with cross-references to the CRM and the e-shop.",
      tables={
          "/root/Household": T(pii=True, desc="A household groups the people living at the same address; the billing unit of the B2C business."),
          "/root/Person": T(name="People (B2C customers)", pii=True, sens="CONFIDENTIAL", reads=3100,
                            desc="One row per natural person: title, names, birth date, e-mail, phones and billing information (IBAN). Personal data under GDPR: every use needs a purpose from the register."),
          "/root/Address": T(pii=True, desc="Postal addresses of households and people, typed and geocoded."),
          "/root/referenceData/Title": {},
      }),
    T(dataspace="Employees", dataset="Employees", domain="HR", owner=HR_TEAM, steward=ANNA, expert=KARIM, refresh="DAILY", sla="Nightly from the HRIS",
      about="HR master: employees and their person record, work contracts, assignments, HR and operating units.",
      tables={
          "/root/Employee": T(pii=True, sens="CONFIDENTIAL", reads=1800, desc="One row per employee: link to the person, professional e-mail, hiring and leaving dates and reasons, status, manager, team. Restricted to HR and line managers."),
          "/root/Person": T(name="Persons (HR)", pii=True, sens="CONFIDENTIAL", desc="Civil identity of employees: civil status, names, maiden name, birth date, gender, marital status. Golden records produced by Match and Merge on the HR feeds."),
          "/root/WorkContract": T(sens="CONFIDENTIAL", desc="Work contracts of an employee with type, classification and dates."),
          "/root/Assignment": T(desc="Assignment of an employee to an operating unit and an HR unit over a period."),
          "/root/HRUnit": {}, "/root/OperatingUnit": {},
          "/root/ReferenceData/KeyEmployeeFunction": {}, "/root/ReferenceData/LeavingReason": {}, "/root/ReferenceData/HiringReason": {},
          "/root/ReferenceData/CivilStatus": {}, "/root/ReferenceData/Status": T(name="Employee status"), "/root/ReferenceData/MaritalStatus": {},
          "/root/ReferenceData/ProfessionalCategory": {}, "/root/ReferenceData/Classification": {}, "/root/ReferenceData/Profile": {},
      }),
    T(dataspace="2024-10-11T14:34:55.348", dataset="CurrentOrganization", domain="HR", owner=HR_TEAM, steward=ANNA, refresh="WEEKLY", sla=None,
      about="Current organisation of the group: employees, teams and locations (Organization dataspace).",
      tables={"/root/Employees": T(pii=True, desc="Employees of the current organisation with their team and location."),
              "/root/Teams": {}, "/root/Locations": {}}),
    T(dataspace="BurgerProducts", dataset="BurgerProducts", domain="PRODUCT", owner=PRODUCT_TEAM, steward=INES, refresh="DAILY", sla="Nightly from the PIM",
      about="Product catalogue of the burger chain: product lines, products, ingredients and menus.",
      tables={
          "/root/ProductLine": {},
          "/root/Product": T(name="Products (burger chain)", tags=["GOLDEN_SOURCE"], reads=2400, desc="Sellable products with their product lines, ingredients, nutrition facts, prices and images. The source of the menus published to the points of sale."),
          "/root/Ingredient": T(desc="Ingredients and sub-ingredients with allergens and nutrition values."),
          "/root/Menu": T(desc="Menus composed of products, with a price and a validity period."),
      }),
    T(dataspace="Material", dataset="Material", domain="PRODUCT", owner=MATERIAL_TEAM, steward=INES, expert=PAUL, refresh="DAILY", sla="Synchronised with SAP MM every night",
      about="SAP-style material master (Alhist model, revision 3): MARA global data with its plant, sales, valuation and unit views, descriptions, documents, prices, and the regulatory, safety and gas blocks.",
      tables={
          "/root/MARA_Table": T(name="Material (MARA)", tags=["GOLDEN_SOURCE", "CERTIFIED"], reads=4100,
                                desc="Global data of a material: identification, classification, dimensions, lifecycle, logistics, regulatory (medical device: UDI, CE certificate, notified body, risk class; pharmaceutical: AMM, CIP13, ATC), safety (dangerous goods, UN substance, pictograms, SDS), gas data (cylinder, pressure, purity), traceability, maintenance, sourcing, sustainability and governance. Keyed by MATNR."),
          "/root/MARC_Table": T(name="Plant view (MARC)", desc="Plant-specific data of a material: MRP controller, purchasing group, procurement, lot size and stock parameters per plant."),
          "/root/MVKE_Table": T(name="Sales view (MVKE)", desc="Sales data of a material per sales organisation and distribution channel."),
          "/root/MBEW_Table": T(name="Valuation view (MBEW)", sens="CONFIDENTIAL", desc="Valuation of a material per plant: valuation class, price control, standard and moving prices. Confidential: cost data."),
          "/root/MARM_Table": T(name="Alternative units (MARM)", desc="Alternative units of measure of a material with conversion factors and EAN per unit."),
          "/root/MaterialDescription": T(desc="Multilingual descriptions of a material."),
          "/root/MaterialDocument": T(desc="Documents attached to a material (data sheets, certificates, images) managed by the Digital Asset Manager."),
          "/root/MaterialGasComposition": T(desc="Composition of a gas product: components and percentages."),
          "/root/MaterialHazard": T(desc="Hazard and precautionary statements (CLP) of a material."),
          "/root/MaterialCharacteristic": T(desc="Characteristic values of a material (classification system)."),
          "/root/KONP_Table": T(name="Price conditions (KONP)", sens="CONFIDENTIAL", desc="Price conditions of a material per condition type, currency and validity. Confidential: purchase and sales prices."),
          "/root/MaterialGroup": {}, "/root/MaterialType": {}, "/root/Country": T(name="Countries (material master)", sens="PUBLIC"), "/root/Currency": T(name="Currencies (material master)", sens="PUBLIC"),
          "/root/UnitOfMeasure": {}, "/root/MaterialStatus": {}, "/root/Plant": {}, "/root/SalesOrganization": {}, "/root/DistributionChannel": {},
          "/root/ValuationClass": {}, "/root/ProductHierarchy": {}, "/root/PurchasingGroup": {}, "/root/MRPController": {}, "/root/ConditionType": {},
          "/root/BusinessPartner": T(desc="Suppliers and manufacturers referenced by the material master (preferred supplier, manufacturer)."),
          "/root/NotifiedBody": T(desc="Notified bodies designated under Regulation (EU) 2017/745 that certify our medical devices; the code is the NB number found in EUDAMED."),
          "/root/RegulatoryFramework": {}, "/root/DeviceRiskClass": {}, "/root/UNSubstance": {}, "/root/HazardStatement": {}, "/root/Pictogram": {},
          "/root/GasComponent": {}, "/root/ValveConnection": {}, "/root/CylinderType": {}, "/root/DocumentType": {}, "/root/Characteristic": {},
      }),
    T(dataspace="Hotels", dataset="Hotels", domain="LOCATION", owner=TRAVEL, steward=SOPHIE, refresh="WEEKLY", sla=None,
      about="Hotel portfolio used by the travel services demo: hotels with address, geolocation, contact details and points of interest.",
      tables={"/root/Hotel": T(reads=640, desc="Hotels and resorts with address, coordinates, contact details and their points of interest. Shown on the location map service."),
              "/root/ReferenceData/Interest": T(name="Points of interest")}),
    T(dataspace="PointOfSale", dataset="PointOfSale", domain="LOCATION", owner=RETAIL, steward=SOPHIE, expert=PAUL, refresh="DAILY", sla="Nightly to the ERP and the e-commerce platform",
      about="Point-of-sale master: stores and corners with type, status, channel, address, geolocation, opening hours, contacts and ERP attributes.",
      tables={
          "/root/PointOfSale": T(name="Points of sale", tags=["GOLDEN_SOURCE"], reads=1900, desc="One row per physical store or corner: brand, type, status, sales channel, address and geolocation, opening and closing dates, surface, ERP attributes (sales organisation, distribution channel, site and cost-centre codes), operating company."),
          "/root/OpeningHours": T(desc="Opening hours of a point of sale per weekday, with exceptions."),
          "/root/StoreContact": T(pii=True, desc="Contacts of a store (manager, security, maintenance): name, role, e-mail and phone. Personal data."),
          "/root/StoreType": {}, "/root/StoreStatus": {}, "/root/SalesChannel": {}, "/root/DistributionChannel": {}, "/root/SalesOrganization": {},
      }),
    T(dataspace="Geographies", dataset="Geographies", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla="Published to every platform on change",
      about="ISO 3166 geographies: countries, subdivisions and the business regions.",
      tables={
          "/root/Country": T(name="Countries (ISO 3166-1)", tags=["GOLDEN_SOURCE", "CERTIFIED"], sens="PUBLIC", reads=9800,
                             desc="ISO 3166-1 countries with numeric, alpha-2 and alpha-3 codes, English and French names, other codes (ITU, FIFA, IOC, FIPS...) and business regions. The authoritative list: the warehouse's REFERENCE.COUNTRY and the material master's country table are copies."),
          "/root/Subdivision": T(name="Subdivisions (ISO 3166-2)", sens="PUBLIC", tags=["GOLDEN_SOURCE"]),
          "/root/BusinessRegion": T(sens="PUBLIC"),
      }),
    T(dataspace="Currencies", dataset="Currencies", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla="Published to every platform on change",
      about="ISO 4217 currencies.",
      tables={"/root/Currency": T(name="Currencies (ISO 4217)", tags=["GOLDEN_SOURCE", "CERTIFIED"], sens="PUBLIC", reads=7200,
                                  desc="ISO 4217 currencies with alphabetic and numeric codes, symbol, minor units and the countries using them. The authoritative list, copied to the warehouse's REFERENCE.CURRENCY.")}),
    T(dataspace="Languages", dataset="Languages", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="ISO 639 languages and the locales derived from them.",
      tables={"/root/Language": T(name="Languages (ISO 639)", sens="PUBLIC", tags=["GOLDEN_SOURCE"]), "/root/Locale": T(sens="PUBLIC")}),
    T(dataspace="GS1", dataset="GPC", domain="REFERENCE", owner=OFFICE, steward=INES, refresh="ON_DEMAND", sla="Loaded from the GS1 release twice a year",
      about="GS1 Global Product Classification: bricks with their core attributes and attribute values.",
      tables={"/root/GlobalProductClassification": T(name="GS1 GPC bricks", sens="PUBLIC", desc="GS1 Global Product Classification hierarchy (segment, family, class, brick) used to classify products for data pools."),
              "/root/CoreAttribute": T(sens="PUBLIC"), "/root/CoreAttributeValue": T(sens="PUBLIC")}),
    T(dataspace="MSCI", dataset="GICS", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="MSCI / S&P Global Industry Classification Standard: sectors, industry groups, industries, sub-industries.",
      tables={"/root/Sector": T(name="GICS sectors", sens="PUBLIC"), "/root/IndustryGroup": T(name="GICS industry groups", sens="PUBLIC"),
              "/root/Industry": T(name="GICS industries", sens="PUBLIC"), "/root/Sub-Industry": T(name="GICS sub-industries", sens="PUBLIC")}),
    T(dataspace="NAICS", dataset="NAICS_2012", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="North American Industry Classification System, 2012 edition (the 2002 and 2007 editions are kept in sibling datasets with a crosswalk).",
      tables={"/root/Sector": T(name="NAICS 2012 sectors", sens="PUBLIC"), "/root/subSector": T(name="NAICS 2012 subsectors", sens="PUBLIC"),
              "/root/industryGroup": T(name="NAICS 2012 industry groups", sens="PUBLIC"), "/root/industry": T(name="NAICS 2012 industries", sens="PUBLIC"),
              "/root/nationalIndustry": T(name="NAICS 2012 national industries", sens="PUBLIC")}),
    T(dataspace="NAICS", dataset="NAICS_Crosswalk", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="Crosswalk between the NAICS editions.", tables={"/root/crosswalk": T(name="NAICS crosswalk", sens="PUBLIC")}),
    T(dataspace="NUCC", dataset="NUCC", domain="REFERENCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="NUCC health care provider taxonomy (US).",
      tables={"/root/nucc": T(name="NUCC provider taxonomy", sens="PUBLIC", desc="Health care provider taxonomy codes of the US National Uniform Claim Committee: grouping, classification, specialisation."),
              "/root/nucc_type": T(name="NUCC types", sens="PUBLIC")}),
    T(dataspace="Eudamed", dataset="Eudamed", domain="MEDICAL_DEVICES", owner=REGULATORY, steward=INES, expert=KARIM, refresh="WEEKLY", sla="Public open data reloaded every week",
      about="EUDAMED open data (model revision 2): actors, devices, certificates, applications and market-surveillance reports with the code lists they use.",
      tables={
          "/root/actors/Actor": T(name="Economic operators", reads=2600, desc="Manufacturers, authorised representatives, importers and system/procedure-pack producers registered in EUDAMED, keyed by SRN. Latest version only. Contact data is the organisation's, not a person's."),
          "/root/actors/ActorName": T(name="Actor names (multilingual)"), "/root/actors/ActorLegislationLink": {},
          "/root/devices/BasicUdiDi": T(name="Basic UDI-DI", desc="Basic UDI-DI: the primary identifier of a device model or family, with risk class, manufacturer and regulatory status."),
          "/root/devices/UdiDiData": T(name="UDI-DI", reads=3300, desc="Device identifiers (UDI-DI) with trade name, reference, manufacturer and authorised representative, risk class and status. 460,000 rows: the largest table of the instance."),
          "/root/notifiedBody/Certificate": T(desc="CE certificates issued by notified bodies: type, status, dates, scope."),
          "/root/notifiedBody/Application": T(desc="Conformity-assessment applications filed with notified bodies."),
          "/root/marketSurveillance/FourYearReviewReport": {},
          "/root/refData/CodeDomain": T(sens="PUBLIC"), "/root/refData/CodeList": T(sens="PUBLIC"), "/root/refData/ActorCategory": T(sens="PUBLIC"),
          "/root/refData/ActorType": T(sens="PUBLIC"), "/root/refData/CountryType": T(sens="PUBLIC"), "/root/refData/Country": T(name="Countries (EUDAMED)", sens="PUBLIC"),
          "/root/refData/Language": T(name="Languages (EUDAMED)", sens="PUBLIC"), "/root/refData/NameKind": T(sens="PUBLIC"),
      }),
    T(dataspace="Governance", dataset="BusinessMetadata", domain="GOVERNANCE", owner=OFFICE, steward=SOPHIE, refresh="ON_DEMAND", sla=None,
      about="Business metadata of the information system: domains, organisations, processes, business glossary and policies.",
      tables={
          "/root/Domain": T(name="Business domains", desc="The seven business domains of the company (Human Resources, Business Development & Corporate Strategy, IT, Marketing, Sales, Common, Finance). The catalog's own domains map to them."),
          "/root/Organization": T(name="Organisations", desc="Organisation chart: group, departments and sub-departments."),
          "/root/Process": T(name="Business processes"),
          "/root/BusinessTerm": T(name="Business terms (glossary)", desc="The business glossary of the FastTrack demos, with definitions, owners and related terms per domain."),
          "/root/Policy": T(name="Policies", desc="Data policies (retention, quality, privacy) attached to domains and business terms."),
          "/root/ReferenceData/Responsibility": {},
      }),
    T(dataspace="Governance", dataset="TechnicalMetadata", domain="GOVERNANCE", owner=OFFICE, steward=SOPHIE, expert=PLATFORM, refresh="ON_DEMAND", sla=None,
      about="Technical metadata of the information system: applications, instances, tables, attributes, data flows and authorisations.",
      tables={
          "/root/Data/Application": T(name="Applications", desc="Applications of the information system (HR MDM, CRM MDM, Salesforce, Counterparties MDM) with their type."),
          "/root/Data/Instance": T(name="Application instances"), "/root/Data/Table": T(name="Tables (technical metadata)"), "/root/Data/Attribute": T(name="Attributes (technical metadata)"),
          "/root/DataFlow/ApplicationFlow": T(name="Flows between applications"), "/root/DataFlow/TableMapping": T(name="Mappings between tables"), "/root/DataFlow/AttributeMapping": T(name="Mappings between attributes"),
          "/root/Authorization/Role": T(name="Roles (technical metadata)"), "/root/Authorization/TableAuthorization": {}, "/root/Authorization/AttributeAuthorization": {},
          "/root/ReferenceData/EnvironmentType": {}, "/root/ReferenceData/AuthorizationType": {},
      }),
    T(dataspace="Governance", dataset="GDPR", domain="GOVERNANCE", owner=DPO, steward=SOPHIE, refresh="ON_DEMAND", sla="Register reviewed quarterly by the DPO",
      about="GDPR register: processing activities, consents, data breaches, data-subject requests, data subjects and third parties, with the privacy glossary and legislation.",
      tables={
          "/root/Management/ProcessingActivity": T(name="Processing activities", sens="CONFIDENTIAL", reads=480, desc="Record of processing activities (art. 30): purpose, lawfulness, data-subject and personal-data categories, security measures, responsibles. The register the catalog's personal-data tags refer to."),
          "/root/Management/Consent": T(name="Consents", sens="CONFIDENTIAL", pii=True, desc="Consents given by data subjects for processing activities and third parties, with dates and withdrawal."),
          "/root/Management/DataBreach": T(name="Data breaches", sens="RESTRICTED", desc="Personal-data breaches with type, impact, affected data subjects and categories, notification to the supervisory authority."),
          "/root/Management/AccessRequest": T(name="Access requests (GDPR)", sens="CONFIDENTIAL", pii=True), "/root/Management/RectificationRequest": T(sens="CONFIDENTIAL", pii=True),
          "/root/Management/PortabilityRequest": T(sens="CONFIDENTIAL", pii=True), "/root/Management/ErasureRequest": T(sens="CONFIDENTIAL", pii=True),
          "/root/Management/ProcessingRestrictionRequest": T(sens="CONFIDENTIAL", pii=True), "/root/Management/ObjectRequest": T(sens="CONFIDENTIAL", pii=True),
          "/root/Parties/DataSubject": T(name="Data subjects", sens="CONFIDENTIAL", pii=True, desc="Natural persons whose data is processed, with cross-references to the customer and employee masters."),
          "/root/Parties/ThirdParty": T(name="Third parties", desc="Processors and recipients of personal data."),
          "/root/Organization/Representative": T(pii=True, desc="Representatives of the controller (DPO, legal representatives) with contact data."),
          "/root/Organization/ConcernedSupervisoryAuthority": {},
          "/root/Documentation/DataPrivacyGlossary": T(sens="PUBLIC"), "/root/Documentation/GDPRLegislation": T(sens="PUBLIC"),
          "/root/ReferenceData/DataSubjectCategory": T(sens="PUBLIC"), "/root/ReferenceData/PersonalDataCategory": T(sens="PUBLIC"), "/root/ReferenceData/ProcessingActivityPurpose": T(sens="PUBLIC"),
          "/root/ReferenceData/LawfulnessOfProcessing": T(sens="PUBLIC"), "/root/ReferenceData/SupervisoryAuthority": T(sens="PUBLIC"), "/root/ReferenceData/Legislation": T(sens="PUBLIC"),
          "/root/ReferenceData/Jurisdiction": T(sens="PUBLIC"), "/root/ReferenceData/SecurityMeasure": T(sens="PUBLIC"), "/root/ReferenceData/SuitableSafeguard": T(sens="PUBLIC"),
          "/root/ReferenceData/DataBreachType": T(sens="PUBLIC"),
      }),
    T(dataspace="Supervision", dataset="Supervision", domain="GOVERNANCE", owner=PLATFORM, steward=None, refresh="REALTIME", sla=None,
      about="Supervision of the platform: workflows, operations, records and messages from validation.",
      tables={"/root/Workflow": T(name="Workflows (supervision)"), "/root/Operation": T(name="Operations (supervision)"),
              "/root/RecordFromValidation": {}, "/root/MessageFromValidation": {}}),
]

# ------------------------------------------------------------------ glossary (EBX-side terms)
TERMS = [  # code, label, definition, synonyms, domain, related, status
    ("COMPANY", "Company", "A legal person we do business with, identified by one golden record in ON EBX and, when it has one, by its LEI. Roles (customer, supplier, partner) are carried separately.",
     ["société", "entreprise", "legal person", "counterparty", "third party"], "PARTY", ["LEGAL_ENTITY", "LEI", "GOLDEN_RECORD"], "APPROVED"),
    ("LEGAL_ENTITY", "Legal entity", "An organisation with its own legal existence (company, association, public body). The legacy FastTrack model; the Companies dataset is its successor.",
     ["entité juridique", "entity", "legal unit"], "PARTY", ["COMPANY"], "DEPRECATED"),
    ("LEI", "Legal Entity Identifier", "20-character ISO 17442 code issued by a local operating unit of the GLEIF network; identifies a legal entity worldwide and gives its legal form, registration authority and parent structure.",
     ["identifiant d'entité juridique", "GLEIF code", "ISO 17442"], "PARTY", ["COMPANY", "REGISTRATION_NUMBER"], "APPROVED"),
    ("REGISTRATION_NUMBER", "Registration number", "Identifier given to a company by a business register (SIREN in France, Companies House number in the UK...). Typed by the registration authority.",
     ["SIREN", "company number", "numéro d'immatriculation", "RCS"], "PARTY", ["LEI", "COMPANY"], "APPROVED"),
    ("GOLDEN_RECORD", "Golden record", "The consolidated, surviving record produced by Match and Merge from several source records of the same real-world entity. Only golden records are published downstream.",
     ["enregistrement de référence", "master record", "survivor", "consolidated record"], "PARTY", ["COMPANY"], "APPROVED"),
    ("HOUSEHOLD", "Household", "The people living at the same address, billed together in the B2C business.", ["foyer", "ménage", "family unit"], "CUSTOMER", ["CUSTOMER"], "APPROVED"),
    ("CHART_OF_ACCOUNTS", "Chart of accounts", "The hierarchical list of accounts used by the general ledger and the consolidation, with type and fiscal calendar.",
     ["plan comptable", "GL accounts", "account hierarchy"], "FINANCE", [], "APPROVED"),
    ("MATERIAL", "Material", "Any item that is purchased, produced, stored or sold, identified by its material number (MATNR) in the SAP-style master. A material can be a medical device, a pharmaceutical or a gas product.",
     ["article", "matériel", "MATNR", "SKU", "item"], "PRODUCT", ["PRODUCT", "PLANT", "UDI_DI"], "APPROVED"),
    ("PLANT", "Plant", "A site (factory, warehouse, filling centre) where materials are stocked or produced; the plant view of a material carries its MRP and purchasing data per plant.",
     ["division", "site", "usine", "WERKS"], "PRODUCT", ["MATERIAL"], "APPROVED"),
    ("POINT_OF_SALE", "Point of sale", "A physical store or corner where products are sold, with a brand, a type, a sales channel and ERP attributes.", ["magasin", "store", "shop", "corner", "PDV"], "LOCATION", ["SALES_CHANNEL"], "APPROVED"),
    ("SALES_CHANNEL", "Sales channel", "The way a sale reaches the customer: own store, franchise, marketplace, e-commerce.", ["canal de vente", "channel"], "LOCATION", ["POINT_OF_SALE"], "APPROVED"),
    ("HOTEL", "Hotel", "A lodging establishment of the travel portfolio, geolocated, with its points of interest.", ["hôtel", "resort", "property"], "LOCATION", [], "APPROVED"),
    ("ECONOMIC_OPERATOR", "Economic operator", "Manufacturer, authorised representative, importer or distributor of medical devices, registered in EUDAMED with a Single Registration Number (SRN).",
     ["opérateur économique", "SRN", "manufacturer", "authorised representative", "fabricant"], "MEDICAL_DEVICES", ["UDI_DI", "NOTIFIED_BODY"], "APPROVED"),
    ("UDI_DI", "UDI-DI", "Device Identifier part of the Unique Device Identification: identifies a specific version or model of a medical device. Grouped under a Basic UDI-DI.",
     ["device identifier", "UDI", "IUD-ID", "GTIN (device)"], "MEDICAL_DEVICES", ["BASIC_UDI_DI", "MATERIAL"], "APPROVED"),
    ("BASIC_UDI_DI", "Basic UDI-DI", "Primary identifier of a device model or family in EUDAMED; the key of the technical documentation and certificates.",
     ["IUD-ID de base", "device family identifier"], "MEDICAL_DEVICES", ["UDI_DI"], "APPROVED"),
    ("NOTIFIED_BODY", "Notified body", "Organisation designated by an EU member state to assess the conformity of medical devices before they are placed on the market; identified by its NB number.",
     ["organisme notifié", "NB", "conformity assessment body"], "MEDICAL_DEVICES", ["ECONOMIC_OPERATOR", "UDI_DI"], "APPROVED"),
    ("NACE", "NACE code", "Statistical classification of economic activities in the European Community (rev. 2): the activity of a company.", ["code APE", "activity code", "NAF"], "REFERENCE", ["GICS", "NAICS"], "APPROVED"),
    ("GICS", "GICS", "Global Industry Classification Standard of MSCI and S&P: sector, industry group, industry and sub-industry of listed companies.", ["industry classification", "MSCI sector"], "REFERENCE", ["NACE", "NAICS"], "APPROVED"),
    ("NAICS", "NAICS", "North American Industry Classification System, the activity classification of the US, Canada and Mexico; several editions with a crosswalk.", ["North American classification", "SIC successor"], "REFERENCE", ["NACE", "GICS"], "APPROVED"),
    ("GPC", "GS1 GPC brick", "GS1 Global Product Classification: the brick a product belongs to, with its core attributes; the classification exchanged through data pools.", ["classification produit GS1", "brick", "GPC code"], "REFERENCE", ["PRODUCT"], "APPROVED"),
    ("LANGUAGE", "Language", "ISO 639 language code; locales combine a language and a country.", ["langue", "ISO 639", "locale"], "REFERENCE", ["COUNTRY"], "APPROVED"),
    ("PROCESSING_ACTIVITY", "Processing activity", "An operation performed on personal data for a purpose, recorded in the GDPR register with its lawfulness, categories and security measures (art. 30).",
     ["traitement", "record of processing", "ROPA entry"], "GOVERNANCE", ["DATA_SUBJECT", "MARKETING_CONSENT"], "APPROVED"),
    ("DATA_SUBJECT", "Data subject", "An identified or identifiable natural person whose personal data is processed; holds the rights of access, rectification, erasure, portability, restriction and objection.",
     ["personne concernée", "individual"], "GOVERNANCE", ["PROCESSING_ACTIVITY"], "APPROVED"),
]
# columns linked to a term: "dataspace/dataset<tablePath>.column" -> term
LINKS = {
    "Companies/Companies/root/Companies.Identification/Id": "COMPANY", "Companies/Companies/root/Companies.Identification/LegalEntityIdentifier": "LEI",
    "Companies/Companies/root/Companies.LegalInformation/registrationNumber": "REGISTRATION_NUMBER", "Companies/Companies/root/Companies.Governance/enrichmentSource": "GOLDEN_RECORD",
    "Companies/Companies/root/Companies.AdditionalInformation/naceCode": "NACE", "Companies/Companies/root/Companies.Address/Country": "COUNTRY",
    "Companies/Companies/root/Companies.LegalInformation/capitalCurrency": "CURRENCY",
    "Companies/Companies/root/CompanyIdentifier.company": "COMPANY", "Companies/Companies/root/CompanyAddress.company": "COMPANY", "Companies/Companies/root/BankAccount.company": "COMPANY",
    "Companies/Companies/root/Contact.company": "COMPANY", "Companies/Companies/root/Role.company": "COMPANY",
    "LegalEntities/LegalEntities/root/LegalEntity.Id": "LEGAL_ENTITY", "LegalEntities/LegalEntities/root/LegalEntity.NAICS": "NAICS",
    "BtoCCustomers/BtoCCustomers/root/Household.id": "HOUSEHOLD", "BtoCCustomers/BtoCCustomers/root/Person.identification/household": "HOUSEHOLD",
    "BtoCCustomers/BtoCCustomers/root/Person.identification/id": "CUSTOMER",
    "Accounts/Accounts/root/Account.Number": "CHART_OF_ACCOUNTS",
    "Employees/Employees/root/Employee.Id": "EMPLOYEE", "2024-10-11T14:34:55.348/CurrentOrganization/root/Employees.Id": "EMPLOYEE",
    "Material/Material/root/MARA_Table.MATNR": "MATERIAL", "Material/Material/root/MARC_Table.MATNR": "MATERIAL", "Material/Material/root/MARC_Table.WERKS": "PLANT",
    "Material/Material/root/Plant.Code": "PLANT", "Material/Material/root/MARA_Table.Regulatory/UDI_DI": "UDI_DI", "Material/Material/root/MARA_Table.Regulatory/BasicUDI_DI": "BASIC_UDI_DI",
    "Material/Material/root/MARA_Table.Regulatory/NotifiedBody": "NOTIFIED_BODY", "Material/Material/root/NotifiedBody.Code": "NOTIFIED_BODY",
    "Material/Material/root/Country.Code": "COUNTRY", "Material/Material/root/Currency.Code": "CURRENCY",
    "BurgerProducts/BurgerProducts/root/Product.Id": "PRODUCT",
    "PointOfSale/PointOfSale/root/PointOfSale.Code": "POINT_OF_SALE", "PointOfSale/PointOfSale/root/PointOfSale.SalesChannel": "SALES_CHANNEL", "PointOfSale/PointOfSale/root/SalesChannel.Code": "SALES_CHANNEL",
    "PointOfSale/PointOfSale/root/PointOfSale.Address/Country": "COUNTRY", "PointOfSale/PointOfSale/root/PointOfSale.Currency": "CURRENCY",
    "Hotels/Hotels/root/Hotel.Id": "HOTEL",
    "Eudamed/Eudamed/root/actors/Actor.srn": "ECONOMIC_OPERATOR", "Eudamed/Eudamed/root/devices/UdiDiData.manufacturerSrn": "ECONOMIC_OPERATOR",
    "Eudamed/Eudamed/root/devices/UdiDiData.primaryDi": "UDI_DI", "Eudamed/Eudamed/root/devices/BasicUdiDi.basicUdi": "BASIC_UDI_DI", "Eudamed/Eudamed/root/devices/UdiDiData.basicUdi": "BASIC_UDI_DI",
    "Eudamed/Eudamed/root/notifiedBody/Certificate.notifiedBodySrn": "NOTIFIED_BODY",
    "Geographies/Geographies/root/Country.Alpha2Code": "COUNTRY", "Currencies/Currencies/root/Currency.AlphaCode": "CURRENCY", "Languages/Languages/root/Language.Code": "LANGUAGE",
    "Companies/Companies/root/ReferenceData/NaceCode.Code": "NACE", "MSCI/GICS/root/Sector.Code": "GICS", "NAICS/NAICS_2012/root/Sector.Code": "NAICS", "GS1/GPC/root/GlobalProductClassification.Code": "GPC",
    "Governance/GDPR/root/Management/ProcessingActivity.Id": "PROCESSING_ACTIVITY", "Governance/GDPR/root/Parties/DataSubject.Id": "DATA_SUBJECT",
    "Governance/GDPR/root/Management/Consent.DataSubject": "DATA_SUBJECT",
}

# ------------------------------------------------------------------ data products
PRODUCTS = [  # code, name, description, domain, owner, expert, member tables, refresh, sla, status, tags
    ("COMPANY_360", "Company 360", "Everything ON EBX knows about a company in one product: golden record, identifiers, addresses, contacts, bank accounts and group structure, enriched from GLEIF. Bank data is confidential.",
     "PARTY", PARTY_TEAM, JEAN, ["Companies/Companies/root/Companies", "Companies/Companies/root/CompanyIdentifier", "Companies/Companies/root/CompanyAddress", "Companies/Companies/root/Contact", "Companies/Companies/root/BankAccount", "Companies/Companies/root/CompanyRelationship"],
     "DAILY", "Golden records available every morning after the enrichment", "PUBLISHED", ["GOLDEN_SOURCE", "CERTIFIED"]),
    ("MATERIAL_MASTER", "Material master", "The SAP-style material master with its views: the product of record for the ERP, the e-commerce platform and the regulatory reporting. Prices and valuation are confidential.",
     "PRODUCT", MATERIAL_TEAM, PAUL, ["Material/Material/root/MARA_Table", "Material/Material/root/MARC_Table", "Material/Material/root/MVKE_Table", "Material/Material/root/MBEW_Table", "Material/Material/root/MARM_Table", "Material/Material/root/MaterialDescription", "Material/Material/root/KONP_Table"],
     "DAILY", "Synchronised with SAP MM every night", "PUBLISHED", ["GOLDEN_SOURCE"]),
    ("STORE_NETWORK", "Store network", "Points of sale with opening hours and contacts, ready for the store locator, the ERP and the logistics planning.",
     "LOCATION", RETAIL, PAUL, ["PointOfSale/PointOfSale/root/PointOfSale", "PointOfSale/PointOfSale/root/OpeningHours", "PointOfSale/PointOfSale/root/StoreContact", "PointOfSale/PointOfSale/root/SalesChannel", "PointOfSale/PointOfSale/root/StoreType"],
     "DAILY", "Nightly", "PUBLISHED", []),
    ("ISO_CODE_LISTS", "ISO code lists", "Countries, subdivisions, currencies, languages and locales as governed in ON EBX. The single source every platform copies from - the warehouse's REFERENCE schema included.",
     "REFERENCE", OFFICE, None, ["Geographies/Geographies/root/Country", "Geographies/Geographies/root/Subdivision", "Currencies/Currencies/root/Currency", "Languages/Languages/root/Language", "Languages/Languages/root/Locale"],
     "ON_DEMAND", "Published on change", "PUBLISHED", ["GOLDEN_SOURCE", "CERTIFIED"]),
    ("INDUSTRY_CLASSIFICATIONS", "Industry classifications", "NACE, GICS, NAICS and GPC side by side, for the activity of a company and the classification of a product.",
     "REFERENCE", OFFICE, None, ["Companies/Companies/root/ReferenceData/NaceCode", "MSCI/GICS/root/Sector", "MSCI/GICS/root/Sub-Industry", "NAICS/NAICS_2012/root/industry", "GS1/GPC/root/GlobalProductClassification"],
     "ON_DEMAND", None, "PUBLISHED", []),
    ("EUDAMED_REGISTRY", "EUDAMED device registry", "Economic operators, devices (Basic UDI-DI, UDI-DI) and certificates from the European medical-device database, for regulatory affairs and the material master's compliance checks.",
     "MEDICAL_DEVICES", REGULATORY, KARIM, ["Eudamed/Eudamed/root/actors/Actor", "Eudamed/Eudamed/root/devices/BasicUdiDi", "Eudamed/Eudamed/root/devices/UdiDiData", "Eudamed/Eudamed/root/notifiedBody/Certificate"],
     "WEEKLY", "Reloaded from the open data every week", "PUBLISHED", []),
    ("GDPR_REGISTER", "GDPR register", "The record of processing activities with consents, breaches and data-subject requests. Restricted to the DPO office; the catalog's personal-data tags point to it.",
     "GOVERNANCE", DPO, None, ["Governance/GDPR/root/Management/ProcessingActivity", "Governance/GDPR/root/Management/Consent", "Governance/GDPR/root/Management/DataBreach", "Governance/GDPR/root/Parties/DataSubject"],
     "ON_DEMAND", "Reviewed quarterly", "PUBLISHED", []),
    ("HR_CORE", "HR core", "Employees, persons, contracts and assignments for the HR analytics; every use needs an HR approval.",
     "HR", HR_TEAM, KARIM, ["Employees/Employees/root/Employee", "Employees/Employees/root/Person", "Employees/Employees/root/WorkContract", "Employees/Employees/root/Assignment"],
     "DAILY", "Nightly from the HRIS", "DRAFT", []),
]

# ------------------------------------------------------------------ manual lineage: EBX -> warehouse and EBX -> EBX
PUBLICATION_EDGES = [  # (EBX qualifiedName, column) -> (DEMO_H2 qualifiedName, column), type, expression
    (("Geographies/Geographies/root/Country", "Alpha2Code"), ("REFERENCE.COUNTRY", "ISO2"), "IDENTITY", "Alpha2Code"),
    (("Geographies/Geographies/root/Country", "Alpha3Code"), ("REFERENCE.COUNTRY", "ISO3"), "IDENTITY", "Alpha3Code"),
    (("Geographies/Geographies/root/Country", "Name"), ("REFERENCE.COUNTRY", "NAME"), "IDENTITY", "Name (English)"),
    (("Currencies/Currencies/root/Currency", "AlphaCode"), ("REFERENCE.CURRENCY", "CODE"), "IDENTITY", "AlphaCode"),
    (("Currencies/Currencies/root/Currency", "Label"), ("REFERENCE.CURRENCY", "NAME"), "IDENTITY", "Label"),
    (("Currencies/Currencies/root/Currency", "Symbol"), ("REFERENCE.CURRENCY", "SYMBOL"), "IDENTITY", "Symbol"),
    (("Currencies/Currencies/root/Currency", "Decimal"), ("REFERENCE.CURRENCY", "MINOR_UNITS"), "IDENTITY", "Decimal"),
]
INTERNAL_EDGES = [  # EBX -> EBX copies and checks (both sides in this inventory)
    (("Geographies/Geographies/root/Country", "Alpha2Code"), ("Material/Material/root/Country", "Code"), "IDENTITY", "Alpha2Code - subset of the countries used by the material master"),
    (("Geographies/Geographies/root/Country", "Alpha3Code"), ("Material/Material/root/Country", "ISO3"), "IDENTITY", "Alpha3Code"),
    (("Geographies/Geographies/root/Country", "Name"), ("Material/Material/root/Country", "Label_EN"), "IDENTITY", "Name"),
    (("Geographies/Geographies/root/Country", "NameFR"), ("Material/Material/root/Country", "Label_FR"), "IDENTITY", "NameFR"),
    (("Currencies/Currencies/root/Currency", "AlphaCode"), ("Material/Material/root/Currency", "Code"), "IDENTITY", "AlphaCode"),
    (("Currencies/Currencies/root/Currency", "Label"), ("Material/Material/root/Currency", "Label_EN"), "IDENTITY", "Label"),
    (("Currencies/Currencies/root/Currency", "Symbol"), ("Material/Material/root/Currency", "Symbol"), "IDENTITY", "Symbol"),
    (("Currencies/Currencies/root/Currency", "Decimal"), ("Material/Material/root/Currency", "DecimalDigits"), "IDENTITY", "Decimal"),
    (("Eudamed/Eudamed/root/devices/UdiDiData", "primaryDi"), ("Material/Material/root/MARA_Table", "Regulatory/UDI_DI"), "FILTER", "UDI-DI of the material checked against EUDAMED (latestVersion = true)"),
    (("Eudamed/Eudamed/root/devices/UdiDiData", "riskClassCode"), ("Material/Material/root/MARA_Table", "Regulatory/RiskClass"), "TRANSFORMATION", "EUDAMED risk class code mapped to the DeviceRiskClass list"),
    (("Eudamed/Eudamed/root/devices/BasicUdiDi", "basicUdi"), ("Material/Material/root/MARA_Table", "Regulatory/BasicUDI_DI"), "FILTER", "Basic UDI-DI of the device family"),
    (("Eudamed/Eudamed/root/actors/Actor", "name"), ("Material/Material/root/NotifiedBody", "Name"), "FILTER", "actorTypeCode = notified body"),
]

# ------------------------------------------------------------------ helpers on the metamodel
EBX_TYPE = {"string": "STRING", "text": "STRING", "email": "STRING", "uri": "STRING", "name": "STRING", "color": "STRING", "int": "INTEGER", "integer": "INTEGER", "decimal": "DECIMAL", "date": "DATE", "dateTime": "TIMESTAMP",
            "time": "TIME", "boolean": "BOOLEAN", "foreignKey": "STRING", "anyURI": "STRING", "locale": "STRING", "html": "STRING", "password": "STRING"}
SKIP_FIELDS = ("Linked_Field_", "Association_Reverse", "crossRef")


def walk(fields, pk_paths, out):
    for f in fields:
        name = f.get("pathInRecord") or f.get("name")
        if any(name.startswith(s) or name.split("/")[-1] == s for s in SKIP_FIELDS):
            continue
        if f.get("type") == "group":
            walk(f.get("fields") or [], pk_paths, out)
            continue
        if f.get("type") == "association" or not f.get("isTerminal", True):
            continue
        t = f.get("type") or "string"
        native = t
        if f.get("foreignKey"):
            fk = f["foreignKey"]
            native = "foreignKey -> " + ((fk["dataspace"] + "/" + fk["dataset"]) if fk.get("dataspace") else "") + fk.get("tablePath", "")  # dataspace comes B-prefixed
        elif f.get("enumeration"):
            native = t + " (enumeration)"
        if f.get("maxOccurs") not in (None, 1, "1"):
            native = "list<" + native + ">"
        if f.get("valueFunction"):
            native += ", computed"
        if f.get("autoIncrement"):
            native += ", auto-increment"
        mandatory = any(k.get("type") == "mandatory" for k in f.get("constraints") or []) or (f.get("minOccurs") or 0) >= 1
        out.append(T(name=name, label=f.get("label") or name, desc=f.get("description"), dataType=EBX_TYPE.get(t, "STRING"), native=native,
                     nullable=not mandatory, pk=("/" + name) in pk_paths, fk=f.get("foreignKey")))
    return out


PII_TAGS = {"email": ("EMAIL", "CONFIDENTIAL"), "phone": ("PHONE", "CONFIDENTIAL"), "mobile": ("PHONE", "CONFIDENTIAL"), "telephone": ("PHONE", "CONFIDENTIAL"),
            "birthdate": ("DATE_OF_BIRTH", "CONFIDENTIAL"), "dateofbirth": ("DATE_OF_BIRTH", "CONFIDENTIAL"), "firstname": ("PERSON_NAME", "CONFIDENTIAL"),
            "lastname": ("PERSON_NAME", "CONFIDENTIAL"), "maidenname": ("PERSON_NAME", "CONFIDENTIAL"), "fullname": ("PERSON_NAME", "CONFIDENTIAL"),
            "street": ("POSTAL_ADDRESS", "CONFIDENTIAL"), "city": ("POSTAL_ADDRESS", "CONFIDENTIAL"), "zipcode": ("POSTAL_ADDRESS", "CONFIDENTIAL"),
            "postalcode": ("POSTAL_ADDRESS", "CONFIDENTIAL"), "address": ("POSTAL_ADDRESS", "CONFIDENTIAL")}
SENS_RANK = {"PUBLIC": 0, "INTERNAL": 1, "CONFIDENTIAL": 2, "RESTRICTED": 3}


def classify(col, pii):
    """Tags and sensitivity of a column from its name (no values are sampled here)."""
    n = col["name"].split("/")[-1].lower().replace("_", "")
    if "iban" in n:
        return ["IBAN"] + (["PERSONAL_DATA"] if pii else []), "CONFIDENTIAL"
    if "salary" in n or "salaire" in n:
        return ["SALARY", "PERSONAL_DATA"], "RESTRICTED"
    if "password" in n or "secret" in n or "apikey" in n:
        return ["SECRET"], "RESTRICTED"
    if not pii:
        return [], None
    for key, (tag, sens) in PII_TAGS.items():
        if key in n:
            return [tag, "PERSONAL_DATA"], sens
    return [], None


# ================================================================== 1. domains
for code, label, desc, owner, order in DOMAINS:
    log("Domain", code, *upsert("Domain", code, {"code": code, "label": label, "description": desc, "owner": owner, "displayOrder": order}))

# ================================================================== 2. source
SCHEMAS = ", ".join(sorted({d["dataspace"] for d in DATASETS}))
log("Source", SOURCE, *upsert("Source", SOURCE, {
    "id": SOURCE, "label": "ON EBX - Test instance (master data)", "platform": "EBX", "environment": "TEST",
    "lineageNamespace": "ebx://localhost:8080", "owner": OFFICE, "active": True, "lastScanAt": NOW, "lastScanStatus": "OK",
    "schemaFilter": SCHEMAS[:255],
    "lastScanMessage": "Inventory described from the data models (Data Services metamodel) by demo/seed_ebx.py",
    "description": "The ON EBX instance the catalog runs on: the master and reference data it governs, one asset per table of the functional "
                   "dataspaces (parties, products, locations, reference data, governance, organisation, supervision). Scanned through the EBX "
                   "connector once demo/seed_publication.py has attached it (metamodel, row counts, samples, foreign keys as lineage); "
                   "descriptions, owners, glossary and products come from demo/seed_ebx.py.",
}))

# ================================================================== 2b. glossary (before the columns, which reference the terms)
for code, label, definition, synonyms, domain, related, status in TERMS:
    log("GlossaryTerm", code, *upsert("GlossaryTerm", code, {"code": code, "label": label, "definition": definition, "synonyms": synonyms, "domain": domain,
                                                            "owner": OFFICE, "status": status, "relatedTerms": related}))

# ================================================================== 3. assets and columns
existing_assets = {a["qualifiedName"]: a for a in rows("Asset") if a.get("source") == SOURCE}
existing_columns = {cc["columnKey"]: cc for cc in rows("Column") if (cc.get("columnKey") or "").startswith(SOURCE + ":")}
metas, counts, fk_edges = {}, {}, []
new_assets = []
for ds in DATASETS:
    base = f"{V}B{urllib.parse.quote(ds['dataspace'], safe='')}/{ds['dataset']}"  # the Organization dataspace has a timestamp for a name
    for path, ov in ds["tables"].items():
        qn = f"{ds['dataspace']}/{ds['dataset']}{path}"
        s, d = call("GET", f"{base}{path}?pageSize=2&includeMetamodel=true&includeContent=false")
        if s != 200 or "meta" not in d:
            print("  metamodel unavailable:", qn, s, str(d)[:120])
            continue
        meta = d["meta"]
        s, cnt = call("GET", f"{base}{path}:count")
        count = cnt.get("count") if s == 200 and isinstance(cnt, dict) else None
        cols = walk(meta.get("fields") or [], meta.get("primaryKeyFields") or [], [])
        metas[qn], counts[qn] = (ds, path, ov, meta, cols), count
        pii = ov.get("pii", False)
        col_sens = [classify(cc, pii)[1] for cc in cols]
        col_tags = {t for cc in cols for t in classify(cc, pii)[0]}
        sens = ov.get("sens") or max([x for x in col_sens if x] + ["PUBLIC" if ds["domain"] == "REFERENCE" else "INTERNAL"], key=SENS_RANK.get)
        tags = list(ov.get("tags", [])) + (["PERSONAL_DATA"] if "PERSONAL_DATA" in col_tags and "PERSONAL_DATA" not in ov.get("tags", []) else [])
        desc = ov.get("desc") or meta.get("description") or f"{meta.get('label') or path.split('/')[-1]} of the {ds['dataset']} dataset ({ds['dataspace']} dataspace). {ds['about']}"
        if "reads" in ov:
            reads = ov["reads"]
        else:
            reads = pseudo(qn, 40, 900) if "/ReferenceData/" not in path and "/refData/" not in path and "/referenceData/" not in path else pseudo(qn, 5, 120)
        fields = {"source": SOURCE, "kind": "TABLE", "schemaName": f"{ds['dataspace']}/{ds['dataset']}", "physicalName": path, "qualifiedName": qn,
                  "assetKey": f"{SOURCE}:{qn}", "businessName": ov.get("name") or meta.get("label") or path.split("/")[-1], "description": desc[:4000],
                  "domain": ds["domain"], "owner": ds["owner"], "steward": ds.get("steward"), "technicalExpert": ds.get("expert"),
                  "refreshFrequency": ds["refresh"], "slaDescription": ds.get("sla"), "lastRefreshedAt": NOW if ds["refresh"] in ("REALTIME", "HOURLY", "DAILY") else "2026-09-08T06:00:00",
                  "rowCount": count, "queryCount30d": reads, "sensitivity": sens, "tags": tags or None, "status": "ACTIVE",
                  "url": f"{base}{path}", "lastSeen": NOW}
        if qn in existing_assets:
            # audit D-07: the asset key is the primary key, sent in the body (it holds slashes, refused encoded in a URL path)
            s, _ = cat("POST", "/Asset?updateOrInsert=true", {"rows": [body(fields)]})
            log("Asset", qn, "upsert", s)
        else:
            fields["firstSeen"] = NOW
            new_assets.append(body(fields))
if new_assets:
    s, d = cat("POST", "/Asset", {"rows": new_assets})
    log("Asset POST", len(new_assets), s, "" if s in (200, 201) else d)
assets = {a["qualifiedName"]: a for a in rows("Asset") if a.get("source") == SOURCE}
aid = lambda qn: assets[qn]["assetKey"]  # what a foreign key to the asset holds (audit D-07)

total_cols, new_cols = 0, 0
for qn, (ds, path, ov, meta, cols) in metas.items():
    if qn not in assets:
        continue
    pii = ov.get("pii", False)
    batch = []
    for i, cc in enumerate(cols, 1):
        key = f"{SOURCE}:{qn}.{cc['name']}"
        tags, sens = classify(cc, pii)
        term = LINKS.get(f"{qn}.{cc['name']}")
        f = {"asset": aid(qn), "name": cc["name"], "columnKey": key, "position": i, "dataType": cc["dataType"], "nativeType": cc["native"],
             "nullable": cc["nullable"], "primaryKey": cc["pk"], "businessName": cc["label"], "description": (cc["desc"] or None),
             "sensitivity": sens, "tags": tags or None, "glossaryTerm": term, "status": "ACTIVE", "lastSeen": NOW}
        if cc["fk"] and cc["fk"].get("dataspace"):
            fk_edges.append((qn, cc["name"], cc["fk"]))
        total_cols += 1
        if key in existing_columns:
            keep = {k: f[k] for k in ("columnKey", "businessName", "description", "nativeType", "nullable", "primaryKey", "sensitivity", "tags", "glossaryTerm", "lastSeen")}
            cat("POST", "/Column?updateOrInsert=true", {"rows": [body(keep)]})
        else:
            f["firstSeen"] = NOW
            batch.append(body(f))
    if batch:
        s, d = cat("POST", "/Column", {"rows": batch})
        if s not in (200, 201):
            print("  Column POST", qn, s, str(d)[:200])
        new_cols += len(batch)
print(f"Assets: {len(assets)} ({len(new_assets)} new); columns: {total_cols} ({new_cols} new)")

columns = {}
for cc in rows("Column"):
    if cc.get("columnKey"):
        columns[cc["columnKey"]] = cc
colid = lambda qn, name: columns.get(f"{SOURCE}:{qn}.{name}")

# ================================================================== 5. data products
for code, name, desc, domain, owner, expert, members, refresh, sla, status, tags in PRODUCTS:
    f = {"code": code, "name": name, "description": desc, "domain": domain, "owner": owner, "technicalExpert": expert, "assets": [aid(m) for m in members if m in assets],
         "refreshFrequency": refresh, "slaDescription": sla, "status": status, "tags": tags or None,
         "lastRefreshedAt": NOW if refresh in ("DAILY", "REALTIME") else "2026-09-08T06:00:00"}
    log("DataProduct", code, *upsert("DataProduct", code, f))

# ================================================================== 6. lineage
existing_edges = {e["edgeKey"] for e in rows("LineageEdge") if e.get("edgeKey")}


def edge(cs, cd, kind, expr, origin, job=None, confidence=100):
    key = f"{cs['columnKey']}>{cd['columnKey']}"
    if key in existing_edges:  # the edge key is the primary key (audit D-07)
        return None
    existing_edges.add(key)
    f = {"edgeKey": key, "fromAsset": cs["asset"], "fromColumn": cs["columnKey"], "toAsset": cd["asset"], "toColumn": cd["columnKey"],
         "transformationType": kind, "transformation": expr, "origin": origin, "confidence": confidence, "active": True, "firstSeen": NOW, "lastSeen": NOW, "job": job}
    return body(f)


# 6a. the publication job (EBX -> warehouse REFERENCE schema)
JOB_NS, JOB_NAME = "ebx://localhost:8080", "publish_reference_data"
jobs = {(j["namespace"], j["name"]): j for j in rows("Job")}
if (JOB_NS, JOB_NAME) not in jobs:
    s, _ = cat("POST", "/Job", {"rows": [body({"namespace": JOB_NS, "name": JOB_NAME, "orchestrator": "EBX", "owner": OFFICE,
                                              "description": "Publication of the ISO code lists (countries, currencies) from ON EBX to the REFERENCE schema of the warehouse, "
                                                             "on every change of the Geographies or Currencies datasets (Connectors outbound flow).",
                                              "sourceCodeLocation": "ebx-connectors: outbound mappings 'Publish countries' / 'Publish currencies'",
                                              "lastRunAt": "2026-09-12T18:05:00", "lastRunStatus": "COMPLETE"})]})
    log("Job", JOB_NAME, s)
    jobs = {(j["namespace"], j["name"]): j for j in rows("Job")}
job = jobs.get((JOB_NS, JOB_NAME))
if job:
    runs = {r["externalRunId"] for r in rows("Run") if str(r.get("job")) == str(job["id"])}
    for rid, start, end, status in [("ebx-pub-20260910-1", "2026-09-10T09:12:00", "2026-09-10T09:12:04", "COMPLETE"), ("ebx-pub-20260911-1", "2026-09-11T16:40:00", "2026-09-11T16:40:03", "COMPLETE"),
                                    ("ebx-pub-20260912-1", "2026-09-12T18:05:00", "2026-09-12T18:05:05", "COMPLETE")]:
        if rid not in runs:
            cat("POST", "/Run", {"rows": [body({"job": str(job["id"]), "externalRunId": rid, "startedAt": start, "endedAt": end, "status": status, "producer": "ebx-connectors"})]})

new_edges = []
h2_columns = {cc["columnKey"]: cc for cc in columns.values() if cc["columnKey"].startswith("DEMO_H2:")}
for (qn, col), (h2qn, h2col), kind, expr in PUBLICATION_EDGES:
    cs, cd = colid(qn, col), h2_columns.get(f"DEMO_H2:{h2qn}.{h2col}")
    if not cs or not cd:
        print("  publication edge skipped (column missing):", qn, col, "->", h2qn, h2col); continue
    e = edge(cs, cd, kind, expr, "MANUAL", str(job["id"]) if job else None)
    if e:
        new_edges.append(e)
for (qn, col), (qn2, col2), kind, expr in INTERNAL_EDGES:
    cs, cd = colid(qn, col), colid(qn2, col2)
    if not cs or not cd:
        print("  internal edge skipped (column missing):", qn, col, "->", qn2, col2); continue
    e = edge(cs, cd, kind, expr, "MANUAL")
    if e:
        new_edges.append(e)
# 6b. cross-dataset foreign keys of the models (origin PLATFORM)
fk_count = 0
for qn, col, fk in fk_edges:
    target = f"{fk['dataspace'][1:] if fk['dataspace'].startswith('B') else fk['dataspace']}/{fk['dataset']}{fk['tablePath']}"  # the metamodel prefixes the dataspace with B
    if target not in metas:
        continue
    pk_paths = metas[target][3].get("primaryKeyFields") or []
    if len(pk_paths) != 1:
        continue
    cs, cd = colid(target, pk_paths[0].lstrip("/")), colid(qn, col)
    if not cs or not cd:
        continue
    e = edge(cs, cd, "IDENTITY", f"foreign key {col} -> {target} (primary key {pk_paths[0]})", "PLATFORM", confidence=100)
    if e:
        new_edges.append(e); fk_count += 1
if new_edges:
    s, d = cat("POST", "/LineageEdge", {"rows": new_edges})
    print("LineageEdge new:", len(new_edges), f"(of which {fk_count} cross-dataset foreign keys)", s, "" if s in (200, 201) else str(d)[:200])
else:
    print("LineageEdge: nothing new")

# ================================================================== 7. history (final states only, nothing launched)
existing_req = {(r["requester"], str(r.get("asset")), r.get("dataProduct")) for r in rows("AccessRequest")}
REQUESTS = [  # requester, dbUser, asset qn, product, purpose, reason, days, requestedAt, status, decidedBy, decidedAt, comment, grantedAt, revokeAt
    ("datascience@corp.example", "DATASCIENCE", None, "COMPANY_360", "ML", "Supplier-risk model: company structure and identifiers as features", 180, "2026-08-25T10:05:00", "GRANTED", PARTY_TEAM, "2026-08-25T15:30:00", "Approved without the bank accounts (BankAccount excluded from the grant)", "2026-08-25T15:30:04", "2027-02-21T15:30:04"),
    ("controlling@corp.example", "CONTROLLING", "Material/Material/root/MBEW_Table", None, "REPORTING", "Inventory valuation report per plant for the quarterly close", 120, "2026-09-01T08:40:00", "GRANTED", MATERIAL_TEAM, "2026-09-01T09:10:00", "Standard controlling access", "2026-09-01T09:10:03", "2026-12-30T09:10:03"),
    ("marketing@corp.example", "MARKETING", "BtoCCustomers/BtoCCustomers/root/Person", None, "ANALYTICS", "Birthday campaign on the whole B2C base", 60, "2026-09-04T11:20:00", "REJECTED", DPO, "2026-09-04T17:45:00", "Rejected: no processing activity covers birthday marketing; file one in the GDPR register first", None, None),
    ("audit@corp.example", "AUDIT", None, "GDPR_REGISTER", "AUDIT", "Annual privacy audit: processing activities and breaches", 30, "2026-07-15T09:00:00", "EXPIRED", DPO, "2026-07-15T10:20:00", "Granted for the audit period", "2026-07-15T10:20:02", "2026-08-14T10:20:02"),
]
for requester, dbu, asset, product, purpose, reason, days, at, status, by, dat, comment, granted, revoke in REQUESTS:
    key = (requester, aid(asset) if asset and asset in assets else "None", product)
    if key in existing_req:
        continue
    f = {"requester": requester, "dbUser": dbu, "purpose": purpose, "reason": reason, "durationDays": days, "requestedAt": at, "status": status,
         "decidedBy": by, "decidedAt": dat, "decisionComment": comment, "grantedAt": granted, "revokeAt": revoke,
         "asset": aid(asset) if asset and asset in assets else None, "dataProduct": product,
         "revokedAt": "2026-08-14T10:21:00" if status == "EXPIRED" else None}
    log("AccessRequest", requester, asset or product, cat("POST", "/AccessRequest", {"rows": [body(f)]})[0])

existing_alerts = {a["title"] for a in rows("Alert")}
ALERTS = [  # kind, severity, asset qn, title, message, recipients, status, createdAt, ackBy
    ("SCHEMA_CHANGE", "INFO", "Companies/Companies/root/Companies", "New columns on Companies/Companies/root/Companies: Lifecycle/leiStatus, leiNextRenewalDate, leiEntityStatus",
     "The Companies model (revision 2) added the LEI lifecycle block from GLEIF. Downstream: data product Company 360.", PARTY_TEAM, "ACKNOWLEDGED", "2026-09-04T18:20:00", MARIE),
    ("SCHEMA_CHANGE", "WARNING", "Material/Material/root/MARA_Table", "Material master: 38 tables, ~90 attributes on MARA (model revision 3)",
     "The Material model was reloaded with the regulatory, safety and gas blocks. Nine new code lists. Downstream: data product Material master, ERP synchronisation.", MATERIAL_TEAM, "ACKNOWLEDGED", "2026-09-11T11:00:00", INES),
    ("OTHER", "INFO", "Eudamed/Eudamed/root/devices/UdiDiData", "EUDAMED weekly reload: 460,036 UDI-DI, 49,342 actors",
     "The weekly open-data reload completed. Two new notified bodies referenced by the material master.", REGULATORY, "SENT", "2026-09-11T13:15:00", None),
]
for kind, sev, asset, title, msg, rec, status, at, ack in ALERTS:
    if title in existing_alerts or asset not in assets:
        continue
    f = {"kind": kind, "severity": sev, "asset": aid(asset), "title": title, "message": msg, "recipients": rec, "status": status, "createdAt": at,
         "sentAt": at, "acknowledgedBy": ack, "acknowledgedAt": at if ack else None}
    log("Alert", title[:60], cat("POST", "/Alert", {"rows": [body(f)]})[0])

print("Done:", {"domains": len(rows("Domain")), "assets(EBX_TEST)": len(assets), "columns(EBX_TEST)": len([k for k in columns if k.startswith(SOURCE + ":")]),
                "terms": len(rows("GlossaryTerm")), "products": len(rows("DataProduct")), "edges": len(rows("LineageEdge"))})
