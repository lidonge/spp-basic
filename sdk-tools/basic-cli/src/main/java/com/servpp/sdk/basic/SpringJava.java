package com.servpp.sdk.basic;

import com.google.googlejavaformat.java.Formatter;
import com.google.googlejavaformat.java.FormatterException;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class SpringJava {
    private static final String NON_CODE =
            "\"\"\"(?s:.*?)\"\"\"|\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'|//[^\\r\\n]*|/\\*(?s:.*?)\\*/";
    private static final String IDENTIFIER = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*";
    private static final Pattern TOKENS = Pattern.compile(NON_CODE + "|" + IDENTIFIER);
    private static final Pattern QUALIFIED_TYPES = Pattern.compile(NON_CODE
            + "|(?<type>(?:(?:com|java|jakarta|org)\\.(?:[a-z][a-zA-Z0-9_]*\\.)+)[A-Z][a-zA-Z0-9_]*)"
            + "|" + IDENTIFIER);
    private static final Pattern IMPORTS = Pattern.compile("(?m)^import (static )?([\\w.*]+);");

    private SpringJava() {}

    static List<String> workerOptions() {
        // The formatter embeds javac's parser. Only the Spring worker needs its internal packages.
        var exports = Stream.of("api", "code", "file", "parser", "tree", "util")
                .map(name -> "--add-exports=jdk.compiler/com.sun.tools.javac." + name + "=ALL-UNNAMED");
        if (Boolean.getBoolean("spp.spring.skipUnsupportedTests"))
            return Stream.concat(exports, Stream.of("-Dspp.spring.skipUnsupportedTests=true")).toList();
        return exports.toList();
    }

    static boolean hasCode(String source, String identifier) {
        return TOKENS.matcher(source).results().map(MatchResult::group).anyMatch(identifier::equals);
    }

    static String replaceCode(String source, String identifier, String replacement) {
        return identifiers(source, token -> token.equals(identifier) ? replacement : token);
    }

    static String replaceInvocation(String source, String token, String method, String traceArgument) {
        var tokens = TOKENS.matcher(source);
        var result = new StringBuilder();
        String marker = "($traceArgument, ";
        int start = 0;
        while (tokens.find()) {
            if (!tokens.group().equals(token)) continue;
            if (source.startsWith(marker, tokens.end())) {
                result.append(source, start, tokens.start()).append(method).append('(').append(traceArgument);
                start = tokens.end() + marker.length();
            } else if (source.startsWith("($traceArgument)", tokens.end())) {
                result.append(source, start, tokens.start()).append(method).append('(');
                if (!traceArgument.isEmpty()) result.append(traceArgument, 0, traceArgument.length() - 2);
                start = tokens.end() + "($traceArgument".length();
            }
        }
        return result.append(source, start, source.length()).toString();
    }

    static String identifiers(String source, Function<String, String> replacement) {
        var tokens = TOKENS.matcher(source);
        var result = new StringBuilder();
        while (tokens.find()) {
            String token = tokens.group();
            if (Character.isJavaIdentifierStart(token.charAt(0)))
                tokens.appendReplacement(result, Matcher.quoteReplacement(replacement.apply(token)));
        }
        return tokens.appendTail(result).toString();
    }

    static String format(String path, String source) throws IOException {
        try {
            return new Formatter().formatSourceAndFixImports(shortenTypes(nameLocals(source)));
        } catch (FormatterException failure) {
            throw new IOException("Formatting emitted Java " + path + ": " + failure.getMessage(), failure);
        }
    }

    private static String nameLocals(String source) {
        var names = new HashSet<String>();
        var generated = new LinkedHashMap<String, String>();
        TOKENS.matcher(source).results().map(MatchResult::group).forEach(token -> {
            if (token.startsWith("$")) generated.put(token, null);
            else names.add(token);
        });
        for (var entry : generated.entrySet()) {
            String token = entry.getKey().substring(1);
            if (token.isEmpty()) continue;
            String[] words = token.split("_");
            var candidate = new StringBuilder(words[0]);
            for (int index = 1; index < words.length; index++)
                if (!words[index].isEmpty()) candidate.append(SpringDomainEmitter.upper(words[index]));
            String name = candidate.toString();
            if (javax.lang.model.SourceVersion.isKeyword(name) || !names.add(name)) {
                String fallback = "spp" + SpringDomainEmitter.upper(name);
                name = fallback;
                for (int ordinal = 2; !names.add(name); ordinal++) name = fallback + ordinal;
            }
            entry.setValue(name);
        }
        return identifiers(source, token -> generated.getOrDefault(token, token));
    }

    private static String shortenTypes(String source) {
        int afterPackage = source.indexOf(';') + 1;
        var matcher = IMPORTS.matcher(source);
        var imports = new HashMap<String, String>();
        int bodyStart = afterPackage;
        while (matcher.find()) {
            bodyStart = matcher.end();
            if (matcher.group(1) == null) imports.put(simpleName(matcher.group(2)), matcher.group(2));
        }
        // Analyze only code, preserving Java strings, Javadoc, and text blocks.
        String body = source.substring(bodyStart);
        var unqualified = new HashSet<String>();
        var qualified = new HashMap<String, String>();
        var ambiguous = new HashSet<String>();
        var types = QUALIFIED_TYPES.matcher(body);
        while (types.find()) {
            String type = types.group("type");
            if (type == null) {
                unqualified.add(types.group());
            } else {
                String name = simpleName(type);
                String previous = qualified.putIfAbsent(name, type);
                if (previous != null && !previous.equals(type)) ambiguous.add(name);
            }
        }
        var added = new TreeSet<String>();
        var rewritten = new StringBuilder();
        types.reset();
        while (types.find()) {
            String type = types.group("type");
            if (type == null) continue;
            String name = simpleName(type);
            String imported = imports.get(name);
            if (type.equals(imported) || imported == null && !unqualified.contains(name) && !ambiguous.contains(name)) {
                types.appendReplacement(rewritten, name);
                if (imported == null) added.add(type);
            }
        }
        types.appendTail(rewritten);
        String newImports = String.join("", added.stream().map(type -> "\nimport " + type + ";").toList());
        return source.substring(0, afterPackage) + newImports + source.substring(afterPackage, bodyStart) + rewritten;
    }

    private static String simpleName(String qualified) {
        return qualified.substring(qualified.lastIndexOf('.') + 1);
    }
}
