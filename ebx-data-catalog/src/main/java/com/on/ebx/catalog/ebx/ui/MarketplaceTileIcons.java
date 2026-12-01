package com.on.ebx.catalog.ebx.ui;

import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;
import com.on.ebx.catalog.core.ContextPaths;

/** Local-only tile identity. Never derives a vendor from asset names or source URLs. */
final class MarketplaceTileIcons {
    private static final String LOCAL = ContextPaths.catalog() + "www/common/images/catalog/navigation/";
    static String logo(String platform, String kind) {
        if ("PRODUCT".equals(kind)) return fallback(kind);
        String vendor = null;
        if ("SALESFORCE".equals(platform)) vendor="Salesforce";
        else if ("POSTGRESQL".equals(platform)) vendor="PostgreSQL";
        else if ("KAFKA".equals(platform)) vendor="Kafka";
        else if ("SHAREPOINT".equals(platform)) vendor="SharePoint";
        else if ("ONEDRIVE".equals(platform)) vendor="OneDrive";
        else if ("GOOGLE_DRIVE".equals(platform)) vendor="GoogleDrive";
        else if ("SQLSERVER".equals(platform)) vendor="SQLServer";
        else if ("MYSQL".equals(platform)) vendor="MySQL";
        else if ("EBX".equals(platform)) vendor="EBX";
        else if ("SNOWFLAKE".equals(platform)) vendor="Snowflake";
        else if ("DATABRICKS".equals(platform)) vendor="Databricks";
        else if ("BIGQUERY".equals(platform)) vendor="BigQuery";
        else if ("SAP".equals(platform)) vendor="SAP";
        else if ("H2".equals(platform)) vendor="H2";
        else if ("ORACLE".equals(platform)) vendor="OracleDatabase";
        else if ("S3".equals(platform)) vendor="S3";
        else if ("GCS".equals(platform)) vendor="GCS";
        else if ("AZURE_BLOB".equals(platform)) vendor="AzureBlob";
        else if ("SERVICENOW".equals(platform)) vendor="ServiceNow";
        else if ("WORKDAY".equals(platform)) vendor="Workday";
        return vendor == null ? fallback(kind) : ContextPaths.connectors()+"www/common/images/connect/logos/"+vendor+".svg";
    }
    static String fallback(String kind) {
        return LOCAL + ("PRODUCT".equals(kind) ? "dataproduct.svg" : "asset.svg");
    }
    static String logoForSource(String platform, String connector, String sourceId, String label) {
        if (connector != null && !connector.trim().isEmpty()) {
            String c = connector.trim();
            if ("PostgreSQL".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/PostgreSQL.svg";
            if ("Salesforce".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/Salesforce.svg";
            if ("Kafka".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/Kafka.svg";
            if ("Snowflake".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/Snowflake.svg";
            if ("Databricks".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/Databricks.svg";
            if ("BigQuery".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/BigQuery.svg";
            if ("SAP".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/SAP.svg";
            if ("H2".equalsIgnoreCase(c) || "CatalogDemoH2".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/H2.svg";
            if ("FastTrackCatalogLocal".equalsIgnoreCase(c) || "EBX".equalsIgnoreCase(c)) return "/ebx-connectors/www/common/images/connect/logos/EBX.svg";
        }
        if (platform != null && !platform.trim().isEmpty() && !"OTHER".equalsIgnoreCase(platform)) {
            String direct = logo(platform.toUpperCase(java.util.Locale.ENGLISH), "TABLE");
            if (direct != null && !direct.endsWith("/asset.svg")) return direct;
        }
        String text = ((sourceId == null ? "" : sourceId) + " " + (label == null ? "" : label)).toLowerCase(java.util.Locale.ENGLISH);
        if (text.contains("collibra")) return "/ebx-connectors/www/common/images/connect/logos/Collibra.svg";
        if (text.contains("jde") || text.contains("edwards")) return "/ebx-connectors/www/common/images/connect/logos/JDEdwards.svg";
        if (text.contains("snowflake")) return "/ebx-connectors/www/common/images/connect/logos/Snowflake.svg";
        if (text.contains("databricks")) return "/ebx-connectors/www/common/images/connect/logos/Databricks.svg";
        if (text.contains("sap")) return "/ebx-connectors/www/common/images/connect/logos/SAP.svg";
        if (text.contains("postgres")) return "/ebx-connectors/www/common/images/connect/logos/PostgreSQL.svg";
        if (text.contains("salesforce")) return "/ebx-connectors/www/common/images/connect/logos/Salesforce.svg";
        if (text.contains("kafka")) return "/ebx-connectors/www/common/images/connect/logos/Kafka.svg";
        if (text.contains("ebx") || text.contains("fasttrack")) return "/ebx-connectors/www/common/images/connect/logos/EBX.svg";
        if (text.contains("purview")) return "/ebx-connectors/www/common/images/connect/logos/MicrosoftPurview.svg";
        if (text.contains("alation")) return "/ebx-connectors/www/common/images/connect/logos/Alation.svg";
        return "/ebx-connectors/www/common/images/connect/logos/default.svg";
    }
    static String permittedPlatform(Adaptation source, Session session) {
        try {
            if(source==null || session==null) return null;
            SessionPermissions p=session.getPermissions();
            if(p.getHomeAccessPermission(source.getHome()).isHidden()
                || p.getAdaptationAccessPermission(source.getContainer()).isHidden()
                || p.getNodeAccessPermission(source.getContainerTable().getTableNode(),source.getContainer()).isHidden()
                || p.getNodeAccessPermission(source.getSchemaNode(),source).isHidden()) return null;
            SchemaNode field=source.getSchemaNode().getNode(Path.parse("./platform"));
            if(field==null || p.getNodeAccessPermission(field,source).isHidden()) return null;
            return source.getString(Path.parse("./platform"));
        } catch(RuntimeException denied) {return null;}
    }
    static String html(String platform,String kind) {
        return "<div class=\"ftmk-tile-icon\" aria-hidden=\"true\"><img width=\"48\" height=\"48\" alt=\"\" src=\""
            +logo(platform,kind)+"\" data-icon-fallback=\""+fallback(kind)+"\"/></div>";
    }
    static String sourceLogoHtml(String platform, String connector, String sourceId, String label) {
        String logoUrl = logoForSource(platform, connector, sourceId, label);
        String fallbackUrl = "/ebx-connectors/www/common/images/connect/logos/default.svg";
        return "<div class=\"ftmk-tile-icon\" aria-hidden=\"true\"><img width=\"48\" height=\"48\" alt=\"\" src=\""
            +logoUrl+"\" data-icon-fallback=\""+fallbackUrl+"\"/></div>";
    }
}
