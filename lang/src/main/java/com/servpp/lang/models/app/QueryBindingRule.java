package com.servpp.lang.models.app;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * APP binding of a query service result to a query provider: {@code query rows using mybatis "mappers/m.xml#stmt" svc;}.
 * The result is the service parameter at {@code argumentIndex}, or its {@code member} path.
 */
public record QueryBindingRule(String provider, String reference, int argumentIndex, String member,
                               com.servpp.lang.models.SppClass rowClass, boolean collection) {
    public QueryBindingRule(String provider, String reference, int argumentIndex, String member) {
        this(provider, reference, argumentIndex, member, null, false);
    }
    public QueryBindingRule {
        member = member == null ? "" : member;
    }

    private static final Pattern PARAMETER =
            Pattern.compile("#\\{\\s*([A-Za-z_][A-Za-z0-9_.]*)(?:\\s*,[^}]*)?\\s*}");
    private static final Set<String> ALWAYS_RENDERED = Set.of("where", "trim", "set");

    /** Statically bound inputs of the selected statement. Conditional SQL retains optional parameters. */
    public Set<String> requestPaths(Path sourceRoot) {
        int separator = reference.lastIndexOf('#');
        if (!"mybatis".equals(provider) || sourceRoot == null || separator <= 0) return Set.of();
        try {
            Path root = sourceRoot.toRealPath();
            Path file = root.resolve(reference.substring(0, separator)).toRealPath();
            if (!file.startsWith(root) || !file.getFileName().toString().endsWith(".xml")) return Set.of();
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            var mapper = factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
            if (!"mapper".equals(mapper.getTagName())) return Set.of();
            var sql = new java.util.HashMap<String, Element>();
            Element statement = null;
            for (var node = mapper.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element element)) continue;
                String id = element.getAttribute("id");
                if ("sql".equals(element.getTagName())) sql.put(id, element);
                else if ("select".equals(element.getTagName()) && id.equals(reference.substring(separator + 1)))
                    statement = element;
            }
            var paths = new HashSet<String>();
            if (statement != null) collectParameters(statement, sql, new HashSet<>(), paths);
            return paths;
        } catch (java.io.IOException | javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException unavailable) {
            // The target's query emitter owns mapper validation and diagnostics.
            return Set.of();
        }
    }

    private static void collectParameters(Element statement, java.util.Map<String, Element> sql,
                                          Set<Element> visited, Set<String> paths) {
        if (!visited.add(statement)) return;
        for (var node = statement.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                PARAMETER.matcher(node.getNodeValue()).results().forEach(match -> paths.add(match.group(1)));
            } else if (node instanceof Element element) {
                if (ALWAYS_RENDERED.contains(element.getTagName())) collectParameters(element, sql, visited, paths);
                else if ("include".equals(element.getTagName())) {
                    var fragment = sql.get(element.getAttribute("refid"));
                    if (fragment != null) collectParameters(fragment, sql, visited, paths);
                }
            }
        }
    }
}
