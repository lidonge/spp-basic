package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringQueryMapper {
    private SpringQueryMapper() { }

    static java.util.function.Function<java.util.Set<String>, String> select(Path source, String reference, String namespace,
                                                                           String resultType) throws CompilationException {
        int separator = reference.lastIndexOf('#');
        if (source == null || separator <= 0 || separator == reference.length() - 1)
            throw unsupported("APP MyBatis query reference " + reference);
        var resource = reference.substring(0, separator);
        try {
            Path file = source.resolve(resource).normalize().toRealPath();
            if (!file.startsWith(source.toRealPath()) || !resource.endsWith(".xml") || !Files.isRegularFile(file))
                throw unsupported("APP MyBatis query mapper outside the source tree " + reference);

            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new org.xml.sax.InputSource(new StringReader("")));
            var document = builder.parse(file.toFile());
            var mapper = document.getDocumentElement();
            if (!"mapper".equals(mapper.getTagName())) throw unsupported("APP MyBatis mapper root " + reference);
            mapper.setAttribute("namespace", namespace);

            String statementId = reference.substring(separator + 1);
            Element select = null;
            var children = mapper.getChildNodes();
            for (int index = children.getLength() - 1; index >= 0; index--) {
                if (!(children.item(index) instanceof Element child)) continue;
                if ("sql".equals(child.getTagName())) {
                    validateFragment(child, reference);
                } else if ("select".equals(child.getTagName()) && statementId.equals(child.getAttribute("id"))) {
                    if (select != null) throw unsupported("duplicate APP MyBatis statement " + reference);
                    select = child;
                } else mapper.removeChild(child);
            }
            if (select == null || select.hasAttribute("resultMap") || select.hasAttribute("parameterMap")
                    || select.hasAttribute("databaseId") || select.hasAttribute("parameterType")
                    || select.hasAttribute("statementType") && !"PREPARED".equals(select.getAttribute("statementType"))
                    || !Set.of("", "result", resultType.substring(resultType.lastIndexOf('.') + 1))
                            .contains(select.getAttribute("resultType")))
                throw unsupported("APP MyBatis query mapping " + reference);
            validateFragment(select, reference);
            select.setAttribute("id", "select");
            select.setAttribute("resultType", resultType);

            return identifiers -> {
                try {
                    quoteIdentifiers(mapper, identifiers);
                    var transformer = TransformerFactory.newInstance();
                    transformer.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                    transformer.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                    transformer.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
                    var writer = transformer.newTransformer();
                    writer.setOutputProperty(OutputKeys.DOCTYPE_PUBLIC, "-//mybatis.org//DTD Mapper 3.0//EN");
                    writer.setOutputProperty(OutputKeys.DOCTYPE_SYSTEM, "http://mybatis.org/dtd/mybatis-3-mapper.dtd");
                    var xml = new StringWriter();
                    writer.transform(new DOMSource(document), new StreamResult(xml));
                    return xml.toString();
                } catch (javax.xml.transform.TransformerException | RuntimeException failure) {
                    throw new IllegalStateException("APP MyBatis query mapper " + reference, failure);
                }
            };
        } catch (CompilationException failure) {
            throw failure;
        } catch (Exception failure) {
            throw unsupported("unreadable APP MyBatis query mapper " + reference);
        }
    }

    /**
     * The generated schema creates quoted upper-case identifiers, while hand-written SQL names them unquoted (the database
     * folds them: upper case on H2, lower case on PostgreSQL). Quote the names of the generated tables and columns so the
     * same statement runs on both. Bind parameters and string literals are left alone. A name the statement also defines
     * as an alias (AS name) is quoted only where it is read straight from a table of the same SELECT.
     */
    static void quoteIdentifiers(org.w3c.dom.Node node, java.util.Set<String> identifiers) {
        if (identifiers.isEmpty()) return;
        var aliases = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var alias = java.util.regex.Pattern.compile("(?i)\\bas\\s+([A-Za-z_][A-Za-z0-9_]*)").matcher(node.getTextContent());
        while (alias.find()) aliases.add(alias.group(1));
        var plain = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var ambiguous = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var identifier : identifiers) (aliases.contains(identifier) ? ambiguous : plain).add(identifier);
        var plainName = names(plain);
        var ambiguousName = names(ambiguous);
        var keep = java.util.regex.Pattern.compile("#\\{[^}]*}|'[^']*'");
        var stack = new java.util.ArrayDeque<org.w3c.dom.Node>();
        stack.push(node);
        while (!stack.isEmpty()) {
            var current = stack.pop();
            if (current.getNodeType() == org.w3c.dom.Node.TEXT_NODE) {
                String text = current.getNodeValue();
                var out = new StringBuilder();
                int last = 0;
                var protectedPart = keep.matcher(text);
                while (protectedPart.find()) {
                    out.append(quoteSegment(text.substring(last, protectedPart.start()), plainName, ambiguousName));
                    out.append(protectedPart.group());
                    last = protectedPart.end();
                }
                out.append(quoteSegment(text.substring(last), plainName, ambiguousName));
                current.setNodeValue(out.toString());
            } else for (var child = current.getFirstChild(); child != null; child = child.getNextSibling()) stack.push(child);
        }
    }

    private static java.util.regex.Pattern names(java.util.Set<String> identifiers) {
        if (identifiers.isEmpty()) return null;
        var alternatives = identifiers.stream().sorted((a, b) -> b.length() - a.length())
                .map(java.util.regex.Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        return java.util.regex.Pattern.compile("(?i)(?<![\\w\".{#$:])(?<!as )(" + alternatives + ")(?![\\w\"])");
    }

    private static String quoteSegment(String text, java.util.regex.Pattern plain, java.util.regex.Pattern ambiguous) {
        if (plain != null) text = plain.matcher(text).replaceAll(match -> "\"" + match.group(1).toUpperCase(java.util.Locale.ROOT) + "\"");
        if (ambiguous == null) return text;
        var select = java.util.regex.Pattern.compile("(?i)\\bselect\\b");
        var from = java.util.regex.Pattern.compile("(?i)\\bfrom\\s+\"");
        var out = new StringBuilder();
        var matcher = ambiguous.matcher(text);
        int last = 0;
        while (matcher.find()) {
            String before = text.substring(0, matcher.start());
            int selectAt = -1;
            for (var found = select.matcher(before); found.find(); ) selectAt = found.start();
            int fromAt = -1;
            for (var found = from.matcher(before); found.find(); ) fromAt = found.start();
            boolean fromTable = selectAt >= 0 && fromAt > selectAt && before.indexOf(')', fromAt) < 0;
            out.append(text, last, matcher.start());
            out.append(fromTable ? "\"" + matcher.group(1).toUpperCase(java.util.Locale.ROOT) + "\"" : matcher.group(1));
            last = matcher.end();
        }
        return out.append(text, last, text.length()).toString();
    }

    private static void validateFragment(Element fragment, String reference) throws CompilationException {
        if (fragment.getTextContent().contains("${"))
            throw unsupported("raw SQL substitution in APP MyBatis query " + reference);
        var elements = fragment.getElementsByTagName("*");
        for (int index = 0; index < elements.getLength(); index++) {
            var node = (Element) elements.item(index);
            if ("include".equals(node.getTagName()) && !node.getAttribute("refid").matches("[A-Za-z_][A-Za-z0-9_]*"))
                throw unsupported("external or dynamic SQL fragment in APP MyBatis query " + reference);
        }
    }
}
