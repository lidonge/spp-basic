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

    static String select(Path source, String reference, String namespace, String resultType)
            throws CompilationException {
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
        } catch (CompilationException failure) {
            throw failure;
        } catch (Exception failure) {
            throw unsupported("unreadable APP MyBatis query mapper " + reference);
        }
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
