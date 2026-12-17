package io.openaev.config;

import io.openaev.schema.SchemaUtils;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.EntityType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Computes the {@code @Queryable} schema of every JPA entity once the beans are created, before the
 * web server starts. {@link SchemaUtils} refuses an invalid annotation (e.g. a {@code paths} with a
 * single element), so a mistake fails startup, naming the entity and the member, instead of failing
 * the first request that filters on it. The schemas land in the {@link SchemaUtils} cache, so the
 * requests do not compute them again.
 */
@Component
@RequiredArgsConstructor
public class QueryableSchemaValidator implements SmartInitializingSingleton {

  private final EntityManagerFactory entityManagerFactory;

  @Override
  public void afterSingletonsInstantiated() {
    entityManagerFactory.getMetamodel().getEntities().stream()
        .map(EntityType::getJavaType)
        .forEach(SchemaUtils::schema);
  }
}
