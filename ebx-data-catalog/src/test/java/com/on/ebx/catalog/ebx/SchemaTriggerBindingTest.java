package com.on.ebx.catalog.ebx;

import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** Offline bean-binding check, not a substitute for EBX schema loading. */
public final class SchemaTriggerBindingTest {
    public static void main(String[] args) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document doc = factory.newDocumentBuilder().parse(new File(args[0]));
        NodeList elements = doc.getElementsByTagNameNS("*", "trigger");
        if (elements.getLength() == 0) throw new AssertionError("No triggers checked");
        for (int i = 0; i < elements.getLength(); i++) {
            Element trigger = (Element) elements.item(i);
            Class<?> type = Class.forName(trigger.getAttribute("class"));
            Object bean = type.getDeclaredConstructor().newInstance();
            for (Node child = trigger.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (!(child instanceof Element)) continue;
                String property = child.getLocalName();
                boolean found = false;
                for (PropertyDescriptor descriptor : Introspector.getBeanInfo(type).getPropertyDescriptors()) {
                    if (!descriptor.getName().equals(property) || descriptor.getWriteMethod() == null) continue;
                    Class<?> valueType = descriptor.getPropertyType();
                    String text = child.getTextContent().trim();
                    Object value;
                    if (valueType == String.class) value = text;
                    else if (valueType == boolean.class || valueType == Boolean.class) value = Boolean.valueOf(text);
                    else throw new AssertionError("Unsupported fixture property type: " + type.getName() + "." + property);
                    descriptor.getWriteMethod().invoke(bean, value);
                    found = true;
                    break;
                }
                if (!found) throw new AssertionError("Missing schema bean setter: " + type.getName() + "." + property);
            }
        }
        System.out.println("PASS: schema trigger bean bindings (" + elements.getLength() + ")");
    }
}
