/*
 * Copyright (C) 2025 Smartsheet
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.smartsheet.api.internal.http;

import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the HttpClient 4.x -> 5.x migration: nothing under src/main may reference the old packages, and the
 * ProxyHttpClient sample in ADVANCED.md has to compile against the current Apache types.
 */
class HttpClient5MigrationTest {
    private static final String OLD_PACKAGE = "org.apache." + "http.";

    @Test
    void mainSourcesDoNotReferenceApacheHttpClient4() throws IOException {
        List<String> offenders;
        try (Stream<Path> files = Files.walk(Paths.get("src", "main"))) {
            offenders = files
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> contains(path, OLD_PACKAGE))
                    .map(Path::toString)
                    .collect(Collectors.toList());
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void advancedGuideImportsResolveAgainstHttpClient5() throws IOException {
        String guide = new String(Files.readAllBytes(Paths.get("ADVANCED.md")), StandardCharsets.UTF_8);

        assertThat(guide).doesNotContain(OLD_PACKAGE);
        Matcher imports = Pattern.compile("^import (org\\.apache\\.[\\w.]+);", Pattern.MULTILINE).matcher(guide);
        List<String> unresolved = new ArrayList<>();
        int found = 0;
        while (imports.find()) {
            found++;
            try {
                Class.forName(imports.group(1));
            } catch (ClassNotFoundException e) {
                unresolved.add(imports.group(1));
            }
        }
        assertThat(found).isGreaterThan(0);
        assertThat(unresolved).isEmpty();
    }

    @Test
    void proxySampleInAdvancedGuideCompiles() throws IOException {
        String guide = new String(Files.readAllBytes(Paths.get("ADVANCED.md")), StandardCharsets.UTF_8);
        Matcher block = Pattern.compile("```java\\R((?:(?!```).)*?public class ProxyHttpClient.*?)```", Pattern.DOTALL).matcher(guide);
        assertThat(block.find()).as("ProxyHttpClient sample present in ADVANCED.md").isTrue();
        String source = block.group(1);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///ProxyHttpClient.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        boolean compiled = compiler.getTask(null, null, diagnostics,
                Arrays.asList("-classpath", System.getProperty("java.class.path"), "-proc:none", "-d",
                        Files.createTempDirectory("advanced-md").toString()),
                null, Arrays.asList(file)).call();

        List<String> errors = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> d.getLineNumber() + ": " + d.getMessage(null))
                .collect(Collectors.toList());
        assertThat(errors).isEmpty();
        assertThat(compiled).isTrue();
    }

    private static boolean contains(Path path, String text) {
        try {
            return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).contains(text);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
