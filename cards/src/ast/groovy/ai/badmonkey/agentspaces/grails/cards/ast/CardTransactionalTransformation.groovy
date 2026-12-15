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
package ai.badmonkey.agentspaces.grails.cards.ast

import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MapEntryExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.transform.AbstractASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation

import java.lang.reflect.Modifier

/**
 * Global Groovy AST transformation applying GORM transaction semantics to {@code grails-app/cards}
 * artefacts at compile time (GL-D-02, GL-P-03):
 * <ul>
 *   <li>{@code @AssetQuery} methods receive {@code @ReadOnly} (read-only GORM session)</li>
 *   <li>{@code @AssetOperation} and {@code predict} methods receive {@code @Transactional}</li>
 *   <li>{@code static transactional = false}, {@code @NotTransactional}, {@code @ReadOnly}, and
 *       explicit {@code @Transactional} opt-outs are honored identically to services.</li>
 * </ul>
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.CONVERSION)
class CardTransactionalTransformation extends AbstractASTTransformation {

    private static final String GORM_TRANSACTIONAL = 'grails.gorm.transactions.Transactional'
    private static final String GORM_READ_ONLY = 'grails.gorm.transactions.ReadOnly'
    private static final String GORM_NOT_TRANSACTIONAL = 'grails.gorm.transactions.NotTransactional'
    private static final String SPRING_TRANSACTIONAL = 'org.springframework.transaction.annotation.Transactional'

    private static final Set<String> QUERY_NAMES = Set.of(
            'AssetQuery', 'ai.badmonkey.agentspaces.connect.annotation.AssetQuery'
    )
    private static final Set<String> OP_NAMES = Set.of(
            'AssetOperation', 'ai.badmonkey.agentspaces.connect.annotation.AssetOperation'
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
        String srcName = source.name?.replace('\\', '/')
        if (srcName == null || !srcName.contains('grails-app/cards/')) {
            return
        }
        Class<?> txClass = tryLoad(source, GORM_TRANSACTIONAL)
        Class<?> roClass = tryLoad(source, GORM_READ_ONLY)
        if (txClass == null || roClass == null) {
            return
        }
        ClassNode txNode = ClassHelper.make(txClass)
        ClassNode roNode = ClassHelper.make(roClass)
        for (ClassNode cn : source.AST.classes) {
            applyToClass(cn, txNode, roNode)
        }
    }

    private static void applyToClass(ClassNode classNode, ClassNode txNode, ClassNode roNode) {
        if (classNode.isInterface() || Modifier.isAbstract(classNode.modifiers)) {
            return
        }
        String simple = classNode.nameWithoutPackage
        if (simple == null || !simple.endsWith('Card') || simple.length() <= 'Card'.length()) {
            return
        }
        boolean txOptOut = hasOptOut(classNode) || hasTxAnnotation(classNode.annotations)
        boolean hasValidate = hasValidateField(classNode)
        ClassNode validationClassNode = hasValidate ? ClassHelper.makeWithoutCaching('ai.badmonkey.agentspaces.grails.cards.CardValidation') : null
        for (MethodNode m : classNode.methods) {
            if (Modifier.isStatic(m.modifiers)) {
                continue
            }
            boolean isQuery = hasAny(m.annotations, QUERY_NAMES)
            boolean isOp = hasAny(m.annotations, OP_NAMES)
            if (hasValidate && (isQuery || isOp)) {
                prependValidationCheck(m, validationClassNode)
            }
            if (txOptOut || hasTxAnnotation(m.annotations)) {
                continue
            }
            if (isQuery) {
                m.addAnnotation(new AnnotationNode(roNode))
            } else if (isOp || m.name == 'predict') {
                m.addAnnotation(new AnnotationNode(txNode))
            }
        }
    }

    private static boolean hasValidateField(ClassNode cn) {
        if (cn.getDeclaredField('validate') != null) {
            return true
        }
        for (PropertyNode p : cn.properties) {
            if (p.name == 'validate') {
                return true
            }
        }
        false
    }

    private static void prependValidationCheck(MethodNode m, ClassNode validationClassNode) {
        Statement code = m.code
        if (code == null) {
            return
        }
        List<MapEntryExpression> entries = new ArrayList<>()
        for (Parameter p : m.parameters) {
            String key = extractParamAnnotationName(p) ?: p.name
            entries.add(new MapEntryExpression(new ConstantExpression(key), new VariableExpression(p)))
        }
        Expression call = new StaticMethodCallExpression(
                validationClassNode,
                'validateMethod',
                new ArgumentListExpression(
                        new VariableExpression('this'),
                        new ConstantExpression(m.name),
                        new MapExpression(entries)
                )
        )
        ExpressionStatement checkStmt = new ExpressionStatement(call)
        if (code instanceof BlockStatement) {
            ((BlockStatement) code).statements.add(0, checkStmt)
        } else {
            BlockStatement block = new BlockStatement()
            block.addStatement(checkStmt)
            block.addStatement(code)
            m.setCode(block)
        }
    }

    private static String extractParamAnnotationName(Parameter p) {
        for (AnnotationNode ann : p.annotations) {
            String n = ann.classNode?.name
            if (n == 'Param' || n == 'ai.badmonkey.agentspaces.connect.annotation.Param') {
                Expression val = ann.getMember('value')
                if (val instanceof ConstantExpression && val.value instanceof String && !((String) val.value).isBlank()) {
                    return (String) val.value
                }
            }
        }
        null
    }

    private static boolean hasOptOut(ClassNode cn) {
        FieldNode f = cn.getDeclaredField('transactional')
        if (f != null && isFalse(f.initialExpression)) {
            return true
        }
        for (PropertyNode p : cn.properties) {
            if (p.name == 'transactional' && isFalse(p.initialExpression)) {
                return true
            }
        }
        false
    }

    private static boolean isFalse(Expression e) {
        e instanceof ConstantExpression && Boolean.FALSE.equals(((ConstantExpression) e).value)
    }

    private static boolean hasTxAnnotation(List<AnnotationNode> anns) {
        hasAny(anns, TX_MARKERS)
    }

    private static boolean hasAny(List<AnnotationNode> anns, Set<String> names) {
        if (anns == null) {
            return false
        }
        for (AnnotationNode a : anns) {
            String n = a.classNode?.name
            if (n != null && names.contains(n)) {
                return true
            }
        }
        false
    }

    private static Class<?> tryLoad(SourceUnit source, String className) {
        ClassLoader cl = source.classLoader ?: CardTransactionalTransformation.classLoader
        try {
            return Class.forName(className, false, cl)
        } catch (ClassNotFoundException ignored) {
            return null
        }
    }
}
