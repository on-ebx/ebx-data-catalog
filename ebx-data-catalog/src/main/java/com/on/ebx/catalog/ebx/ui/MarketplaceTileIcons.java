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
        return vendor == null ? fallback(kind) : ContextPaths.connectors()+"www/common/images/connect/logos/"+vendor+".svg";
    }
    static String fallback(String kind) {
        return LOCAL + ("PRODUCT".equals(kind) ? "dataproduct.svg" : "asset.svg");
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
}
