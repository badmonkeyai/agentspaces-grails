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
package ai.badmonkey.agentspaces.grails.ast

import ai.badmonkey.agentspaces.agent.annotation.Durations
import ai.badmonkey.agentspaces.groovy.FleetChecker
import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MapEntryExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.syntax.SyntaxException
import org.codehaus.groovy.transform.AbstractASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation

/**
 * Global Groovy AST transformation applying {@link FleetChecker}'s annotation checks to Grails
 * agents and services at compile time (GL-A-10).
 *
 * <p>Runs on both dynamic and {@code @CompileStatic} Grails artefacts without requiring extra
 * Gradle build configuration. Disable via {@code -Dagentspaces.compileChecks=false}.
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.CANONICALIZATION)
class AgentCompileChecksTransformation extends AbstractASTTransformation {

    static final String ENABLED_PROP = 'agentspaces.compileChecks'

    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        if (source == null || source.AST == null) {
            return
        }
        if ('false'.equalsIgnoreCase(System.getProperty(ENABLED_PROP, 'true'))) {
            return
        }
        for (ClassNode classNode : source.AST.classes) {
            checkClass(classNode, source)
        }
    }

    private static void checkClass(ClassNode classNode, SourceUnit source) {
        for (MethodNode method : classNode.methods) {
            List<AnnotationNode> verbs = method.annotations.findAll { AnnotationNode a ->
                FleetChecker.VERBS.contains(a.classNode.name)
            }
            if (verbs.isEmpty()) {
                continue
            }
            for (AnnotationNode a : method.annotations) {
                if (FleetChecker.REFUSED_BESIDE_A_VERB.contains(a.classNode.name)) {
                    String simple = a.classNode.nameWithoutPackage
                    String reason = a.classNode.name.endsWith('Memoized')
                            ? 'would answer a repeated cue from its cache'
                            : 'returns before the work runs'
                    fail(source, a, "@${simple} cannot sit on a verb method: the binder calls ${method.name} once per cue and writes what it returns, and ${simple} ${reason}")
                }
            }
            for (AnnotationNode verb : verbs) {
                String simple = verb.classNode.nameWithoutPackage
                ClassNode cue = cueOf(method, simple)
                checkWhere(source, verb.getMember('where'), cue, "@${simple}.where on ${method.name}")
                for (String attr : FleetChecker.DURATIONS) {
                    checkDuration(source, verb.getMember(attr), "@${simple}.${attr} on ${method.name}")
                }
                if (simple == 'Ballot' && method.returnType != ClassHelper.STRING_TYPE) {
                    fail(source, method, "a @Ballot method returns the chosen option as a String (or null to abstain); ${method.name} returns ${method.returnType.nameWithoutPackage}")
                }
            }
        }
    }

    private static ClassNode cueOf(MethodNode node, String verb) {
        Parameter[] params = node.parameters
        if (params == null || params.length == 0) {
            return null
        }
        verb == 'SpaceReduce' && params.length > 1 ? params[1].type : params[0].type
    }

    private static void checkWhere(SourceUnit source, Expression where, ClassNode cue, String what) {
        if (where == null || cue == null) {
            return
        }
        Set<String> components = FleetChecker.componentsOf(cue)
        if (components == null) {
            return
        }
        List<Expression> items
        if (where instanceof ListExpression) {
            items = ((ListExpression) where).expressions
        } else if (where instanceof MapExpression) {
            items = ((MapExpression) where).mapEntryExpressions.collect { MapEntryExpression e -> e.keyExpression }
        } else {
            items = [where]
        }
        for (Expression item : items) {
            String text = constant(item)
            if (text == null) {
                continue
            }
            String field = text.split('!=|=')[0].trim()
            if (!components.contains(field)) {
                fail(source, item, "${what}: ${cue.nameWithoutPackage} has no component '${field}'; components: ${components.sort()}")
            }
        }
    }

    private static void checkDuration(SourceUnit source, Expression value, String what) {
        String text = constant(value)
        if (text == null) {
            return
        }
        try {
            Durations.parse(text)
        } catch (IllegalArgumentException e) {
            fail(source, value, "${what}: ${e.message}")
        }
    }

    private static String constant(Expression e) {
        e instanceof ConstantExpression ? String.valueOf(((ConstantExpression) e).value) : null
    }

    private static void fail(SourceUnit source, ASTNode at, String message) {
        int line = at != null && at.lineNumber > 0 ? at.lineNumber : 1
        int col = at != null && at.columnNumber > 0 ? at.columnNumber : 1
        source.addError(new SyntaxException(message, line, col))
    }
}
