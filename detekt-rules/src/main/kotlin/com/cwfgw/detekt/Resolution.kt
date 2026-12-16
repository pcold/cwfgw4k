package com.cwfgw.detekt

import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Resolved, never spelled: this repo's loggers are variously `log`, `poolMetricsLog`,
 * `acquireLog` and `sweepLog`, and matching a receiver's name would be the
 * forgeable check these rules exist to replace.
 */
@OptIn(KaExperimentalApi::class)
internal fun KaSession.resolvedCallableName(expression: KtCallExpression): String? =
    expression.resolveSymbol()?.callableId?.asSingleFqName()?.asString()

/**
 * A value read off a Java API arrives as a flexible `String!`, which is neither a class type
 * nor a String to `isStringType` — so without this it lands in the catch-all and is reported
 * as an opaque type rather than as the unconstant String it is.
 */
internal fun KaSession.normalized(type: KaType): KaType =
    when (val expanded = type.fullyExpandedType) {
        is KaFlexibleType -> expanded.lowerBound
        is KaDefinitelyNotNullType -> expanded.original
        else -> expanded
    }

internal fun KaClassType.qualifiedName(): String = classId.asSingleFqName().asString()
