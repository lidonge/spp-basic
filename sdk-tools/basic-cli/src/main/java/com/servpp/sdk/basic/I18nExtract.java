package com.servpp.sdk.basic;

import com.servpp.generator.GeneratorUtil;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

final class I18nExtract {
    private I18nExtract() { }

    static Map<String, Object> run(String[] args) throws Exception {
        if (args.length < 4 || !args[1].equals("extract"))
            throw new IllegalArgumentException("Use i18n extract --locale TAG [--source DIR] [--profile NAME].");
        var options = new LinkedHashMap<String, String>();
        for (int i = 2; i < args.length; i += 2) {
            if (i + 1 >= args.length || !java.util.Set.of("--locale", "--source", "--profile").contains(args[i])
                    || options.putIfAbsent(args[i], args[i + 1]) != null)
                throw new IllegalArgumentException("Use i18n extract --locale TAG [--source DIR] [--profile NAME].");
        }
        String locale = options.get("--locale");
        if (locale == null || !locale.matches("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*"))
            throw new IllegalArgumentException("Choose a supported locale tag, such as en-US.");
        Path source = Path.of(options.getOrDefault("--source", "src/main/spp"));
        if (!Files.isDirectory(source)) throw new IllegalArgumentException("Choose an existing S++ source directory.");

        var project = GeneratorUtil.readTranslationProject(source.toFile(), options.get("--profile"));
        Map<Path, Map<String, String>> pending = new LinkedHashMap<>();
        for (var domain : project.getSppDomainMap().values()) {
            var rules = domain.getRuleBlock();
            if (locale.equals(rules.getDefaultLocale()) || !rules.getSupportedLocales().contains(locale)) continue;
            var replies = rules.getReplyFormats();
            Path directory = replies.resourceDirectory();
            if (directory == null)
                throw new IllegalArgumentException("Declare an i18n resource directory in PHY for " + domain.getName() + ".");
            var file = directory.resolve(locale + ".properties");
            var defaults = pending.computeIfAbsent(file, unused -> new TreeMap<>());
            for (var entry : replies.defaults(domain).entrySet()) {
                String previous = defaults.putIfAbsent(entry.getKey(), entry.getValue());
                if (previous != null && !previous.equals(entry.getValue()))
                    throw new IllegalArgumentException("Conflicting default texts for " + entry.getKey() + " in " + file);
            }
        }
        if (pending.isEmpty()) throw new IllegalArgumentException("No domain uses " + locale + " as a non-default locale.");
        Map<String, Integer> written = new LinkedHashMap<>();
        for (var entry : pending.entrySet()) written.put(entry.getKey().toString(), append(entry.getKey(), entry.getValue()));
        return Map.of("locale", locale, "files", written);
    }

    private static int append(Path file, Map<String, String> defaults) throws IOException {
        Files.createDirectories(file.getParent());
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            var existing = new Properties();
            existing.load(Channels.newReader(channel, StandardCharsets.UTF_8));
            long originalSize = channel.size();
            StringBuilder additions = new StringBuilder();
            int count = 0;
            for (var entry : defaults.entrySet()) {
                if (existing.containsKey(entry.getKey())) continue;
                if (additions.isEmpty() && originalSize > 0) additions.append('\n');
                String comment = entry.getValue().replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n");
                additions.append("# ").append(comment).append('\n').append(entry.getKey()).append("=\n");
                count++;
            }
            if (count > 0) {
                var bytes = StandardCharsets.UTF_8.encode(additions.toString());
                channel.position(originalSize);
                try {
                    while (bytes.hasRemaining()) channel.write(bytes);
                } catch (IOException failure) {
                    try { channel.truncate(originalSize); }
                    catch (IOException rollback) { failure.addSuppressed(rollback); }
                    throw failure;
                }
            }
            return count;
        }
    }
}
