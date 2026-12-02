package io.openaev.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an open tenant handler that answers a caller of no tenant with nothing of the tenant, and
 * lets {@code TenantInterceptor} pass that caller. Only the handlers named in {@code
 * OpenTenantRouteTxCtxArchTest} carry it.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AnswersCallerOfNoTenantWithNothing {}
