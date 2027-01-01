package com.example.service;

import dev.cel.common.CelAbstractSyntaxTree;
import dev.cel.common.CelValidationResult;
import dev.cel.common.types.SimpleType;
import dev.cel.compiler.CelCompiler;
import dev.cel.compiler.CelCompilerBuilder;
import dev.cel.compiler.CelCompilerFactory;
import dev.cel.runtime.CelRuntime;
import dev.cel.runtime.CelRuntimeFactory;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Google CEL (Common Expression Language) evaluator for deterministic {@code NEXT} edge
 * predicates and {@code MCP_TOOL} argument templates.
 *
 * CEL is non-Turing-complete, sandboxed, human-readable, and LLM-friendly — safe even for
 * AI-proposed graph updates.
 */
@Singleton
public class SafeExpressionEvaluator {

    private static final Logger LOG = LoggerFactory.getLogger(SafeExpressionEvaluator.class);
    private static final Pattern PLACEHOLDER = Pattern.compile("^\\$\\{([a-zA-Z0-9_.]+)}$");
    private static final Pattern INLINE_PLACEHOLDER = Pattern.compile("\\$\\{([a-zA-Z0-9_.]+)}");
    private static final Pattern UNQUOTED_PLACEHOLDER = Pattern.compile(":\\s*(\\$\\{[a-zA-Z0-9_.]+\\})");

    private final JsonMapper jsonMapper;
    private final CelRuntime celRuntime;

    public SafeExpressionEvaluator(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
        this.celRuntime = CelRuntimeFactory.standardCelRuntimeBuilder().build();
    }

    /**
     * Quotes any bare {@code ${...}} placeholders (a common LLM output quirk like
     * {@code {"flag": ${event.flag}}}) and verifies the result is a valid JSON object.
     */
    public String sanitizeArgsTemplate(String argsTemplateJson) {
        if (argsTemplateJson == null || argsTemplateJson.isBlank()) {
            return "{}";
        }
        return UNQUOTED_PLACEHOLDER.matcher(argsTemplateJson.trim()).replaceAll(": \"$1\"");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> renderArgs(String argsTemplateJson, Map<String, Object> context) {
        if (argsTemplateJson == null || argsTemplateJson.isBlank()) {
            return Map.of();
        }
        String sanitized = sanitizeArgsTemplate(argsTemplateJson);
        try {
            Map<String, Object> raw = jsonMapper.readValue(sanitized, Map.class);
            Map<String, Object> resolved = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : raw.entrySet()) {
                resolved.put(entry.getKey(), resolveValue(entry.getValue(), context));
            }
            return resolved;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to render MCP argsTemplate: " + argsTemplateJson, e);
        }
    }

    /**
     * Validates a CEL expression against the expected top-level variable names before
     * storing an AI-proposed edge in the graph.
     */
    public boolean isValidExpression(String expr, Collection<String> variableNames) {
        if (expr == null || expr.isBlank()) {
            return false;
        }
        String trimmed = expr.trim();
        if ("default".equalsIgnoreCase(trimmed)) {
            return true;
        }
        try {
            CelCompiler compiler = buildCompiler(variableNames);
            CelValidationResult validation = compiler.compile(trimmed);
            return !validation.hasError();
        } catch (Exception e) {
            return false;
        }
    }

    public boolean evaluate(String expr, Map<String, Object> context) {
        if (expr == null || expr.isBlank()) {
            return false;
        }
        String trimmed = expr.trim();
        if ("default".equalsIgnoreCase(trimmed)) {
            return true;
        }

        try {
            Map<String, Object> celVars = normalizeForCel(context);
            CelCompiler compiler = buildCompiler(celVars.keySet());
            CelValidationResult validation = compiler.compile(trimmed);
            if (validation.hasError()) {
                LOG.warn("CEL compile error for expression '{}': {}", trimmed, validation.getErrorString());
                return false;
            }
            CelAbstractSyntaxTree ast = validation.getAst();
            CelRuntime.Program program = celRuntime.createProgram(ast);
            Object result = program.eval(celVars);
            return result instanceof Boolean b && b;
        } catch (Exception e) {
            LOG.warn("CEL evaluation error for expression '{}': {}", trimmed, e.getMessage());
            return false;
        }
    }

    private CelCompiler buildCompiler(Collection<String> variableNames) {
        CelCompilerBuilder builder = CelCompilerFactory.standardCelCompilerBuilder();
        for (String name : variableNames) {
            builder.addVar(name, SimpleType.DYN);
        }
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> normalizeForCel(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            out.put(entry.getKey(), normalizeValue(entry.getValue()));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Object normalizeValue(Object val) {
        if (val instanceof Integer i) {
            return i.longValue();
        }
        if (val instanceof Map<?, ?> m) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                nested.put(String.valueOf(e.getKey()), normalizeValue(e.getValue()));
            }
            return nested;
        }
        if (val instanceof List<?> list) {
            List<Object> nested = new ArrayList<>(list.size());
            for (Object item : list) {
                nested.add(normalizeValue(item));
            }
            return nested;
        }
        return val;
    }

    private Object resolveValue(Object raw, Map<String, Object> context) {
        if (raw instanceof String s) {
            Matcher exact = PLACEHOLDER.matcher(s.trim());
            if (exact.matches()) {
                return lookupPath(exact.group(1), context);
            }
            Matcher inline = INLINE_PLACEHOLDER.matcher(s);
            StringBuilder sb = new StringBuilder();
            while (inline.find()) {
                Object val = lookupPath(inline.group(1), context);
                inline.appendReplacement(sb, Matcher.quoteReplacement(val == null ? "" : String.valueOf(val)));
            }
            inline.appendTail(sb);
            return sb.toString();
        }
        return raw;
    }

    private Object lookupPath(String path, Map<String, Object> context) {
        Object current = context;
        for (String segment : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else {
                return null;
            }
        }
        return current;
    }
}
