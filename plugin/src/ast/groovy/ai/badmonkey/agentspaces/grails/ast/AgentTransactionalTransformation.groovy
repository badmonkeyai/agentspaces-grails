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

import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.transform.AbstractASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation

import java.lang.reflect.Modifier

/**
 * Global Groovy AST transformation applying GORM {@code @Transactional} semantics to verb methods
 * of {@code grails-app/agents/*Agent.groovy} artefacts at compile time (GL-P-01 to GL-P-03).
 *
 * <p>Runs in {@link CompilePhase#CONVERSION} so Grails' own {@code TransactionalTransform}
 * ({@link CompilePhase#CANONICALIZATION}) discovers the added {@code @Transactional} annotation
 * naturally and weaves Hibernate 7 transaction management around each verb method.
 *
 * <p>Opt-outs (GL-P-03):
 * <ul>
 *   <li>{@code static transactional = false} on the agent class disables transformation for all methods.</li>
 *   <li>{@code @NotTransactional} on a method leaves that method non-transactional.</li>
 *   <li>{@code @ReadOnly} or explicit {@code @Transactional} on a method or class is preserved as declared.</li>
 *   <li>{@code -Dagentspaces.transactional=false} disables the transformation globally at compile time.</li>
 * </ul>
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.CONVERSION)
class AgentTransactionalTransformation extends AbstractASTTransformation {

    static final String ENABLED_PROP = 'agentspaces.transactional'

    private static final String GORM_TRANSACTIONAL = 'grails.gorm.transactions.Transactional'
    private static final String GORM_READ_ONLY = 'grails.gorm.transactions.ReadOnly'
    private static final String GORM_NOT_TRANSACTIONAL = 'grails.gorm.transactions.NotTransactional'
    private static final String SPRING_TRANSACTIONAL = 'org.springframework.transaction.annotation.Transactional'

    private static final Set<String> VERB_SIMPLE_NAMES = Set.of(
            'SpaceTake', 'SpaceNotify', 'BidFunction', 'Ballot', 'OnDecision',
            'OrderedTake', 'OnEstimate', 'Propose', 'SpaceJoin', 'SpaceReduce'
    )

    private static final Set<String> VERB_FQCNS = Set.of(
            'ai.badmonkey.agentspaces.agent.annotation.SpaceTake',
            'ai.badmonkey.agentspaces.agent.annotation.SpaceNotify',
            'ai.badmonkey.agentspaces.agent.annotation.BidFunction',
            'ai.badmonkey.agentspaces.agent.annotation.Ballot',
            'ai.badmonkey.agentspaces.agent.annotation.OnDecision',
            'ai.badmonkey.agentspaces.agent.annotation.OrderedTake',
            'ai.badmonkey.agentspaces.agent.annotation.OnEstimate',
            'ai.badmonkey.agentspaces.agent.annotation.Propose',
            'ai.badmonkey.agentspaces.agent.annotation.SpaceJoin',
            'ai.badmonkey.agentspaces.agent.annotation.SpaceReduce'
    )

    private static final Set<String> TX_MARKERS = Set.of(
            'Transactional', GORM_TRANSACTIONAL, SPRING_TRANSACTIONAL,
            'ReadOnly', GORM_READ_ONLY,
            'NotTransactional', GORM_NOT_TRANSACTIONAL
    )

    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        if (source == null || source.AST == null) {
            return
        }
        if ('false'.equalsIgnoreCase(System.getProperty(ENABLED_PROP, 'true'))) {
            return
        }
        if (!isAgentSource(source)) {
            return
        }
        Class<?> gormTxClass = resolveGormTransactional(source)
        if (gormTxClass == null) {
            return
        }
        ClassNode txClassNode = ClassHelper.make(gormTxClass)
        for (ClassNode classNode : source.AST.classes) {
            applyToClass(classNode, txClassNode)
        }
    }

    private static boolean isAgentSource(SourceUnit source) {
        String name = source.name
        if (name == null) {
            return false
        }
        String normalized = name.replace('\\', '/')
        normalized.contains('grails-app/agents/')
    }

    private static void applyToClass(ClassNode classNode, ClassNode txClassNode) {
        if (classNode.isInterface() || Modifier.isAbstract(classNode.modifiers)) {
            return
        }
        String simpleName = classNode.nameWithoutPackage
        if (simpleName == null || !simpleName.endsWith('Agent') || simpleName.length() <= 'Agent'.length()) {
            return
        }
        if (hasTransactionalOptOut(classNode) || hasAnyTxAnnotation(classNode.annotations)) {
            return
        }
        for (MethodNode method : classNode.methods) {
            if (!isVerbMethod(method)) {
                continue
            }
            if (hasAnyTxAnnotation(method.annotations)) {
                continue
            }
            method.addAnnotation(new AnnotationNode(txClassNode))
        }
    }

    private static boolean hasTransactionalOptOut(ClassNode classNode) {
        FieldNode field = classNode.getDeclaredField('transactional')
        if (field != null && isFalseLiteral(field.initialExpression)) {
            return true
        }
        for (PropertyNode prop : classNode.properties) {
            if (prop.name == 'transactional' && isFalseLiteral(prop.initialExpression)) {
                return true
            }
        }
        false
    }

    private static boolean isFalseLiteral(Expression expr) {
        expr instanceof ConstantExpression && Boolean.FALSE.equals(((ConstantExpression) expr).value)
    }

    private static boolean isVerbMethod(MethodNode method) {
        for (AnnotationNode ann : method.annotations) {
            String name = ann.classNode?.name
            if (name != null && (VERB_FQCNS.contains(name) || VERB_SIMPLE_NAMES.contains(name))) {
                return true
            }
        }
        false
    }

    private static boolean hasAnyTxAnnotation(List<AnnotationNode> annotations) {
        if (annotations == null) {
            return false
        }
        for (AnnotationNode ann : annotations) {
            String name = ann.classNode?.name
            if (name != null && TX_MARKERS.contains(name)) {
                return true
            }
        }
        false
    }

    private static Class<?> resolveGormTransactional(SourceUnit source) {
        ClassLoader cl = source.classLoader ?: AgentTransactionalTransformation.classLoader
        try {
            return Class.forName(GORM_TRANSACTIONAL, false, cl)
        } catch (ClassNotFoundException ignored) {
            return null
        }
    }
}
