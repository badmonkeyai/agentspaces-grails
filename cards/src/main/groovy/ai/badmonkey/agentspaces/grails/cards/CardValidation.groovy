/*
 * Copyright 2026 Bad Monkey, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ai.badmonkey.agentspaces.grails.cards

import groovy.lang.Closure
import groovy.lang.GroovyObject
import groovy.lang.GroovyObjectSupport
import groovy.lang.MissingMethodException

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.regex.Pattern

/**
 * Evaluates Grails command-object {@code constraints} declared by {@code static validate = [method: CommandClass]}
 * on a card artefact before an {@code @AssetQuery} or {@code @AssetOperation} runs (GL-D-19).
 *
 * <p>Supports both Grails {@code Validateable} command objects (calling {@code validate()} and
 * collecting {@code errors}) and plain Groovy command classes declaring {@code static constraints = { ... }}
 * (evaluating {@code nullable}, {@code blank}, {@code min}, {@code max}, {@code size}, {@code inList},
 * {@code matches}, and custom {@code validator} closures).
 */
class CardValidation {

    /**
     * Exception thrown when a card's {@code static validate} command object rejects incoming parameters.
     */
    static final class CardValidationException extends IllegalArgumentException {
        final String cardName
        final String methodName
        final List<String> violations

        CardValidationException(String cardName, String methodName, List<String> violations) {
            super("Validation failed for ${cardName}.${methodName}: ${violations.join('; ')}")
            this.cardName = cardName
            this.methodName = methodName
            this.violations = List.copyOf(violations)
        }
    }

    /**
     * Checks {@code static validate} on {@code card}'s class for {@code methodName} and validates
     * {@code params} against the configured command object class.
     */
    static void validateMethod(Object card, String methodName, Map<String, ?> params) {
        if (card == null || methodName == null) {
            return
        }
        Map<String, Class<?>> validators = readValidateMap(card.getClass())
        Class<?> commandClass = validators.get(methodName)
        if (commandClass == null) {
            return
        }
        validateWithCommand(card.getClass().simpleName, methodName, commandClass, params ?: Collections.emptyMap())
    }

    /**
     * Binds {@code params} onto a fresh {@code commandClass} instance and runs its constraints,
     * throwing {@link CardValidationException} if any constraint fails.
     */
    static Object validateWithCommand(String cardName,
                                      String methodName,
                                      Class<?> commandClass,
                                      Map<String, ?> params) {
        Object cmd = commandClass.getDeclaredConstructor().newInstance()
        bindParams(cmd, params)

        List<String> violations = new ArrayList<>()
        // 1. If Grails Validateable is applied, run native validate() first
        if (hasMethod(commandClass, 'validate') && hasMethod(commandClass, 'getErrors')) {
            Object valid = cmd.invokeMethod('validate', new Object[0])
            if (Boolean.FALSE.equals(valid)) {
                Object errors = cmd.invokeMethod('getErrors', new Object[0])
                collectSpringErrors(errors, violations)
            }
        }
        // 2. Always evaluate static constraints closure when Grails Validateable did not collect errors
        if (violations.isEmpty()) {
            Closure<?> constraintsClosure = readConstraintsClosure(commandClass)
            if (constraintsClosure != null) {
                Map<String, Map<String, Object>> rules = parseConstraintRules(constraintsClosure)
                evaluateRules(cmd, rules, violations)
            }
        }

        if (!violations.isEmpty()) {
            throw new CardValidationException(cardName, methodName, violations)
        }
        cmd
    }

    static Map<String, Class<?>> readValidateMap(Class<?> cardClass) {
        Map<String, Object> raw = GrailsCardDeclarationReader.readStaticMap(cardClass, 'validate')
        if (raw.isEmpty()) {
            return Collections.emptyMap()
        }
        Map<String, Class<?>> out = new LinkedHashMap<>()
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.value instanceof Class) {
                out.put(entry.key, (Class<?>) entry.value)
            } else {
                throw new IllegalStateException(
                        "Card ${cardClass.simpleName}: static validate['${entry.key}'] must be a command class, got ${entry.value}")
            }
        }
        out
    }

    private static void bindParams(Object target, Map<String, ?> params) {
        if (params == null || params.isEmpty()) {
            return
        }
        def mpMap = target.metaClass.properties.collectEntries { [it.name, it] }
        for (Map.Entry<String, ?> entry : params.entrySet()) {
            def prop = mpMap.get(entry.key)
            if (prop != null && prop.type != null) {
                Object coerced = coerce(entry.value, prop.type)
                try {
                    prop.setProperty(target, coerced)
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Object coerce(Object value, Class<?> targetType) {
        if (value == null || targetType.isInstance(value)) {
            return value
        }
        String s = String.valueOf(value)
        if (targetType == String) return s
        if (targetType == Integer || targetType == int) return Integer.valueOf(s)
        if (targetType == Long || targetType == long) return Long.valueOf(s)
        if (targetType == Double || targetType == double) return Double.valueOf(s)
        if (targetType == Boolean || targetType == boolean) return Boolean.valueOf(s)
        if (targetType == BigDecimal) return new BigDecimal(s)
        value
    }

    private static boolean hasMethod(Class<?> clazz, String name) {
        for (Method m : clazz.methods) {
            if (m.name == name && m.parameterCount == 0) {
                return true
            }
        }
        false
    }

    private static void collectSpringErrors(Object errors, List<String> violations) {
        if (errors == null) {
            return
        }
        try {
            def allErrors = errors.getProperty('allErrors')
            if (allErrors instanceof Iterable) {
                for (Object err : allErrors) {
                    String field = err.metaClass.hasProperty(err, 'field') ? String.valueOf(err.getProperty('field')) : ''
                    String code = err.metaClass.hasProperty(err, 'code') ? String.valueOf(err.getProperty('code')) : ''
                    String msg = err.metaClass.hasProperty(err, 'defaultMessage') ? err.getProperty('defaultMessage') : null
                    violations.add(msg ? "${field}: ${msg}" : "${field} failed constraint '${code}'")
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Closure<?> readConstraintsClosure(Class<?> clazz) {
        Class<?> cur = clazz
        while (cur != null && cur != Object) {
            try {
                Field f = cur.getDeclaredField('constraints')
                if (Modifier.isStatic(f.modifiers)) {
                    f.setAccessible(true)
                    Object val = f.get(null)
                    if (val instanceof Closure) {
                        return (Closure<?>) val
                    }
                }
            } catch (NoSuchFieldException ignored) {
            }
            cur = cur.superclass
        }
        null
    }

    private static Map<String, Map<String, Object>> parseConstraintRules(Closure<?> closure) {
        Map<String, Map<String, Object>> rules = new LinkedHashMap<>()
        def collector = new GroovyObjectSupport() {
            Object methodMissing(String name, Object args) {
                Object[] arr = (args instanceof Object[]) ? (Object[]) args : ([args] as Object[])
                Map<String, Object> spec = new LinkedHashMap<>()
                if (arr.length > 0 && arr[0] instanceof Map) {
                    spec.putAll((Map<String, Object>) arr[0])
                }
                rules.put(name, spec)
                null
            }
        }
        Closure<?> copy = (Closure<?>) closure.clone()
        copy.delegate = collector
        copy.resolveStrategy = Closure.DELEGATE_FIRST
        copy.call()
        rules
    }

    private static void evaluateRules(Object cmd, Map<String, Map<String, Object>> rules, List<String> violations) {
        for (Map.Entry<String, Map<String, Object>> entry : rules.entrySet()) {
            String propName = entry.key
            Map<String, Object> spec = entry.value
            Object val = null
            try {
                val = cmd.getProperty(propName)
            } catch (Throwable ignored) {
            }

            boolean nullable = Boolean.TRUE.equals(spec.get('nullable'))
            if (val == null) {
                if (!nullable) {
                    violations.add("Property '${propName}' cannot be null")
                }
                continue
            }

            if (val instanceof CharSequence && Boolean.FALSE.equals(spec.get('blank')) && val.toString().trim().isEmpty()) {
                violations.add("Property '${propName}' cannot be blank")
            }

            if (spec.containsKey('inList')) {
                Object listObj = spec.get('inList')
                if (listObj instanceof Collection && !((Collection<?>) listObj).contains(val)) {
                    violations.add("Property '${propName}' value '${val}' is not in allowed list ${listObj}")
                }
            }

            if (spec.containsKey('matches') && val instanceof CharSequence) {
                Pattern pat = Pattern.compile(String.valueOf(spec.get('matches')))
                if (!pat.matcher(val.toString()).matches()) {
                    violations.add("Property '${propName}' value '${val}' does not match pattern '${pat.pattern()}'")
                }
            }

            if (spec.containsKey('min') && val instanceof Comparable) {
                Comparable<?> minVal = (Comparable<?>) coerce(spec.get('min'), val.class)
                if (((Comparable) val).compareTo(minVal) < 0) {
                    violations.add("Property '${propName}' value ${val} is less than minimum ${minVal}")
                }
            }

            if (spec.containsKey('max') && val instanceof Comparable) {
                Comparable<?> maxVal = (Comparable<?>) coerce(spec.get('max'), val.class)
                if (((Comparable) val).compareTo(maxVal) > 0) {
                    violations.add("Property '${propName}' value ${val} exceeds maximum ${maxVal}")
                }
            }

            if (spec.containsKey('size') && spec.get('size') instanceof Range) {
                Range<?> range = (Range<?>) spec.get('size')
                int len = val instanceof CharSequence ? val.length()
                        : (val instanceof Collection ? ((Collection<?>) val).size() : -1)
                if (len >= 0 && !range.contains(len)) {
                    violations.add("Property '${propName}' size ${len} is outside range ${range}")
                }
            }

            if (spec.get('validator') instanceof Closure) {
                Closure<?> validator = (Closure<?>) spec.get('validator')
                Object res = validator.maximumNumberOfParameters >= 2 ? validator.call(val, cmd) : validator.call(val)
                if (Boolean.FALSE.equals(res)) {
                    violations.add("Property '${propName}' failed custom validator")
                } else if (res instanceof String) {
                    violations.add("Property '${propName}': ${res}")
                }
            }
        }
    }
}
