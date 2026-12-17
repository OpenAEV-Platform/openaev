package io.openaev.jsonapi;

import static io.openaev.jsonapi.GenericJsonApiIUtils.resolveType;
import static io.openaev.utils.reflection.ClazzUtils.instantiate;
import static io.openaev.utils.reflection.CollectionUtils.*;
import static io.openaev.utils.reflection.FieldUtils.getAllFields;
import static io.openaev.utils.reflection.FieldUtils.getAllFieldsAsMap;
import static io.openaev.utils.reflection.FieldUtils.getField;
import static io.openaev.utils.reflection.FieldUtils.setField;
import static io.openaev.utils.reflection.RelationUtils.getAllRelationsAsMap;
import static io.openaev.utils.reflection.RelationUtils.setInverseRelation;
import static java.util.Collections.emptyMap;
import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Base;
import io.openaev.database.model.Document;
import io.openaev.database.model.DualScopeBase;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;
import io.openaev.database.model.TenantIdBase;
import io.openaev.service.FileService;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.metamodel.EntityType;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/* Based on https://jsonapi.org/ */
@Component
@RequiredArgsConstructor
@Slf4j
public class GenericJsonApiImporter<T extends Base> {

  private final EntityManager entityManager;
  @Resource private final ObjectMapper objectMapper;
  private final FileService fileService;

  /** A related resource of a type {@code types} does not allow is skipped, not built nor bound. */
  @Transactional
  public T handleImportEntity(
      JsonApiDocument<ResourceObject> doc,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String writeTenantId,
      ImportTypes types) {
    Objects.requireNonNull(writeTenantId, "writeTenantId must not be null");
    if (doc == null || doc.data() == null) {
      throw new IllegalArgumentException("Data is required to import document");
    }
    if (!types.allowsRoot(doc.data().type())) {
      throw new IllegalArgumentException(
          "Unsupported resource type for this import: " + doc.data().type());
    }
    IncludeOptions options =
        includeOptions == null ? IncludeOptions.of(emptyMap()) : includeOptions;
    BaseEvent.attributeRequestEventsTo(writeTenantId, Base.class);
    return importEntity(doc, options, sanityCheck, writeTenantId, types);
  }

  private T importEntity(
      JsonApiDocument<ResourceObject> doc,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String writeTenantId,
      ImportTypes types) {
    Map<String, ResourceObject> includedMap = toMap(doc.included());
    // Cache keyed by id, with a boolean indicating whether the entity should be persisted or not at
    // the end
    Map<String, Pair<T, Boolean>> entityCache = new HashMap<>();
    List<CanRemapWeakRelationships> entitiesNeedingRemapping = new ArrayList<>();

    T entity =
        buildEntity(
            doc.data(),
            includedMap,
            entityCache,
            entitiesNeedingRemapping,
            includeOptions,
            true,
            false,
            writeTenantId,
            types);
    T toPersist = Optional.ofNullable(sanityCheck).map(check -> check.apply(entity)).orElse(entity);

    // An activated table has a non-nullable tenant_id that nothing fills implicitly, so a
    // row built reflectively here would insert with a null tenant. Attribute every built entity to
    // the resolved write tenant (the request scope), which the bundle has no say in.
    stampTenant(toPersist, writeTenantId);
    entityCache.values().forEach(value -> stampTenant(value.getLeft(), writeTenantId));

    // Persist included entities that not inner relationship, each after the included entities it
    // references: the cache iterates in the order of the id hashes, and an entity persisted before
    // the row of a non-nullable reference fails (a file drop before its document).
    Set<Base> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    entityCache.values().stream()
        .filter(value -> !value.getRight())
        .forEach(value -> pending.add(value.getLeft()));
    for (Pair<T, Boolean> value : entityCache.values()) {
      persistAfterReferences(value.getLeft(), pending);
    }

    // Validate constraint
    entityManager.flush();

    // persists a first time to obtain generated IDs for all db-bound entities
    // to enable establishing a map from exported ID to new ID
    entityManager.persist(toPersist);

    Map<String, String> swappedIds =
        entityCache.entrySet().stream()
            .collect(
                Collectors.toMap(Map.Entry::getKey, (entry) -> entry.getValue().getLeft().getId()));

    for (CanRemapWeakRelationships crwr : entitiesNeedingRemapping) {
      crwr.remap(swappedIds);
    }
    // persist a second time to account for remappedIds
    entityManager.persist(toPersist);
    return entity;
  }

  /**
   * Persists a pending included entity after the pending entities it references through a
   * many-to-one or an owning one-to-one, so no reference points at a transient row. An entity is
   * taken out of {@code pending} before its references are visited, which ends a cycle.
   */
  private void persistAfterReferences(Base entity, Set<Base> pending) {
    if (!pending.remove(entity)) {
      return;
    }
    for (Field field : getAllFields(entity.getClass())) {
      if (isOwningSingleReference(field)
          && getField(entity, field) instanceof Base referenced
          && pending.contains(referenced)) {
        persistAfterReferences(referenced, pending);
      }
    }
    // A reference may have cascaded to this entity (a payload to its detection remediations)
    if (entityManager.contains(entity)) {
      return;
    }
    if (entity.getId() != null && entityManager.find(entity.getClass(), entity.getId()) != null) {
      entityManager.merge(entity);
    } else {
      entityManager.persist(entity);
    }
  }

  private static boolean isOwningSingleReference(Field field) {
    OneToOne oneToOne = field.getAnnotation(OneToOne.class);
    return field.isAnnotationPresent(ManyToOne.class)
        || (oneToOne != null && oneToOne.mappedBy().isEmpty());
  }

  public void handleImportDocument(
      JsonApiDocument<ResourceObject> doc, Map<String, byte[]> extras, String writeTenantId) {
    handleImportDocument(doc, extras, writeTenantId, ImportTypes.ANY);
  }

  public void handleImportDocument(
      JsonApiDocument<ResourceObject> doc,
      Map<String, byte[]> extras,
      String writeTenantId,
      ImportTypes types) {
    if (doc.included() != null) {
      for (Object o : doc.included()) {
        // Parsed from the archive, included resources are maps until converted.
        ResourceObject ro = (ResourceObject) safeConvert(o, ResourceObject.class);
        if (ro != null
            && resolveType(Document.class).equals(ro.type())
            && types.allowsRelated(ro.type())) {
          Map<String, Object> attrs = ro.attributes();
          // The export keys the extras by document_target.
          if (attrs != null && attrs.containsKey("document_target")) {
            String target = String.valueOf(attrs.get("document_target"));
            byte[] fileBytes = extras.get(target);
            if (fileBytes != null && !isContentAddressed(target, fileBytes)) {
              // The archive is user input: a target that is not the hash of its bytes could
              // overwrite the object of another document of the tenant.
              log.warn("Skipping imported document file: target does not match its content");
            } else if (fileBytes != null) {
              try (InputStream in = new ByteArrayInputStream(fileBytes)) {
                String contentType = Files.probeContentType(Path.of(target));
                fileService.uploadFile(
                    Objects.requireNonNull(writeTenantId, "writeTenantId"),
                    target,
                    in,
                    fileBytes.length,
                    contentType);
              } catch (Exception e) {
                throw new RuntimeException(e);
              }
            }
          }
        }
      }
    }
  }

  /** Whether {@code target} is the content-addressed name of {@code bytes}: {@code md5.ext}. */
  private static boolean isContentAddressed(String target, byte[] bytes) {
    try {
      String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
      return target.startsWith(md5 + ".") && target.indexOf('/') < 0 && target.indexOf('\\') < 0;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Attributes a reflectively built tenant-scoped entity with no tenant to the resolved write
   * tenant. Only an unset tenant is stamped: an entity whose tenant a {@code sanityCheck} already
   * set (the imported root) or that was loaded from the database is left untouched.
   */
  private void stampTenant(Object entity, String writeTenantId) {
    if (entity instanceof TenantBase tenantScoped && tenantScoped.getTenant() == null) {
      tenantScoped.setTenant(new Tenant(writeTenantId));
    }
  }

  private Map<String, ResourceObject> toMap(List<Object> included) {
    if (included == null || included.isEmpty()) {
      return Map.of();
    }
    Map<String, ResourceObject> map = new LinkedHashMap<>();
    for (Object o : included) {
      ResourceObject ro = (ResourceObject) safeConvert(o, ResourceObject.class);
      if (ro != null) {
        map.put(ro.id(), ro);
      }
    }
    return map;
  }

  private void addToRemapping(
      List<CanRemapWeakRelationships> entitiesNeedingRemapping, Object obj) {
    if (!(obj instanceof CanRemapWeakRelationships) || entitiesNeedingRemapping.contains(obj)) {
      return;
    }
    entitiesNeedingRemapping.add((CanRemapWeakRelationships) obj);
  }

  /**
   * Builds an entity from a JSON:API resource object, resolving its attributes and relationships.
   *
   * @param resource the JSON:API resource to convert into a JPA entity
   * @param includedMap lookup of included resources by ID
   * @param entityCache cache of already-built entities to avoid duplicates
   * @param entitiesNeedingRemapping entities that need weak relationship ID remapping after persist
   * @param includeOptions controls which relationships are included, excluded, or conditional
   * @param rootEntity {@code true} if this is the top-level entity being imported (not a related
   *     entity)
   * @param ifExistsOnly when {@code true}, the entity is only resolved if it already exists in the
   *     database (found by {@code @BusinessId}). If the entity is not found, an {@link
   *     IllegalArgumentException} is thrown instead of creating a new instance. This is propagated
   *     from {@link IncludeOptions.IncludeMode#IF_EXISTS_IN_DB} and allows skipping entire
   *     relationship subtrees when a required dependency does not exist in the target database
   *     (e.g. skip a DetectionRemediation if its Collector is not installed).
   * @param writeTenantId the tenant the import writes into; a relationship id that is not in the
   *     bundle is bound only to a row of that tenant
   * @param types the resource types the import may build
   * @return the resolved or newly created entity, or {@code null} if the resource is null
   * @throws IllegalArgumentException if {@code ifExistsOnly} is true and the entity is not found
   */
  private T buildEntity(
      ResourceObject resource,
      Map<String, ResourceObject> includedMap,
      Map<String, Pair<T, Boolean>> entityCache,
      List<CanRemapWeakRelationships> entitiesNeedingRemapping,
      IncludeOptions includeOptions,
      boolean rootEntity,
      boolean ifExistsOnly,
      String writeTenantId,
      ImportTypes types) {
    // Sanity check
    if (resource == null) {
      return null;
    }
    if (entityCache == null) {
      entityCache = new HashMap<>();
    }

    String id = resource.id();
    String type = resource.type();

    if (entityCache.containsKey(id)) {
      return entityCache.get(id).getLeft();
    }

    Class<T> clazz = classForTypeOrThrow(type);

    // Instantiate or load
    T entity = null;

    // For non-root entities with a valid ID and not marked as @InnerRelationship,
    // try loading the existing entity from the database.
    if (!rootEntity && !clazz.isAnnotationPresent(InnerRelationship.class)) {
      List<Field> businessIdFields =
          Arrays.stream(clazz.getDeclaredFields())
              .filter(f -> f.isAnnotationPresent(BusinessId.class))
              .toList();

      if (!businessIdFields.isEmpty()) {
        String tenantClause = writeTenantClause(clazz);
        String jpql =
            "SELECT e FROM "
                + clazz.getSimpleName()
                + " e WHERE "
                + businessIdFields.stream()
                    .map(f -> "e." + f.getName() + " = :" + f.getName())
                    .collect(Collectors.joining(" AND "))
                + tenantClause;

        TypedQuery<T> query = entityManager.createQuery(jpql, clazz);

        for (Field field : businessIdFields) {
          JsonProperty annotation = field.getAnnotation(JsonProperty.class);
          Object value = resource.attributes().get(annotation.value());
          query.setParameter(field.getName(), value);
        }
        if (!tenantClause.isEmpty()) {
          query.setParameter("writeTenantId", writeTenantId);
        }
        List<T> results = query.getResultList();
        if (!results.isEmpty()) {
          entity = results.get(0);
          entityCache.put(entity.getId(), Pair.of(entity, true));
          return entity;
        }
      }
    }

    // In IF_EXISTS_IN_DB mode, reject non-root entities not found in the database
    if (ifExistsOnly) {
      throw new IllegalArgumentException(
          "Entity of type '"
              + clazz.getSimpleName()
              + "' not found in database — skipped (IF_EXISTS_IN_DB mode)");
    }

    // Create new instance if not found.
    if (entity == null) {
      entity = instantiate(clazz);
    }
    if (!rootEntity) {
      entityCache.put(id, Pair.of(entity, clazz.isAnnotationPresent(InnerRelationship.class)));
    }

    this.addToRemapping(entitiesNeedingRemapping, entity);

    // Populate
    applyAttributes(entity, entitiesNeedingRemapping, resource.attributes());
    applyRelationships(
        entity,
        resource.relationships(),
        includedMap,
        entityCache,
        entitiesNeedingRemapping,
        includeOptions,
        writeTenantId,
        types);

    return entity;
  }

  private void applyAttributes(
      T entity,
      List<CanRemapWeakRelationships> entitiesNeedingRemapping,
      Map<String, Object> attributes) {
    if (entity == null || attributes == null || attributes.isEmpty()) {
      return;
    }
    Map<String, Field> fields = getAllFieldsAsMap(entity.getClass());
    for (var e : attributes.entrySet()) {
      Field f = fields.get(e.getKey());
      if (f == null || f.isAnnotationPresent(Id.class)) {
        continue;
      }
      Object cast = safeConvert(e.getValue(), f);
      setField(entity, f, cast);
      this.addToRemapping(entitiesNeedingRemapping, cast);
    }
    if (entity instanceof JsonApiExtraAttributes extra) {
      extra.applyExtraAttributes(attributes);
    }
  }

  private void applyRelationships(
      Object entity,
      Map<String, Relationship> rels,
      Map<String, ResourceObject> includedMap,
      Map<String, Pair<T, Boolean>> entityCache,
      List<CanRemapWeakRelationships> entitiesNeedingRemapping,
      IncludeOptions includeOptions,
      String writeTenantId,
      ImportTypes types) {
    if (entity == null || rels == null || rels.isEmpty()) {
      return;
    }

    Map<String, Field> relations = getAllRelationsAsMap(entity.getClass());

    for (var e : rels.entrySet()) {
      if (!includeOptions.include(e.getKey())) {
        continue;
      }

      Field f = relations.get(e.getKey());
      if (f == null || targetsTenant(f)) {
        continue;
      }

      Relationship rel = e.getValue();
      boolean ifExistsOnly = includeOptions.ifExistsInDb(e.getKey());

      if (isCollection(f)) {
        List<ResourceIdentifier> ids = rel.asMany();

        Collection<Object> target = instantiateCollection(f);
        for (ResourceIdentifier ri : ids) {
          try {
            Object child =
                resolveOrBuildEntity(
                    ri,
                    includedMap,
                    entityCache,
                    entitiesNeedingRemapping,
                    includeOptions,
                    ifExistsOnly,
                    writeTenantId,
                    types);
            if (child != null) {
              target.add(child);
              setInverseRelation(child, entity);
            }
          } catch (IllegalArgumentException ex) {
            // Child entity (or one of its dependencies) could not be resolved — skip it entirely
            log.warn(
                "Skipping child entity (id='{}') in relationship '{}': {}",
                ri != null ? ri.id() : "null",
                e.getKey(),
                ex.getMessage());
            if (ri != null) {
              entityCache.remove(ri.id());
            }
          }
        }
        replaceCollection(entity, f, target);

      } else {
        ResourceIdentifier ri = rel.asOne();
        Object child =
            (ri != null)
                ? resolveOrBuildEntity(
                    ri,
                    includedMap,
                    entityCache,
                    entitiesNeedingRemapping,
                    includeOptions,
                    ifExistsOnly,
                    writeTenantId,
                    types)
                : null;
        setField(entity, f, child);
        if (child != null) {
          setInverseRelation(child, entity);
        }
      }
    }
  }

  /**
   * A bundle never chooses a tenant. The exporter does not emit these relations, which are all
   * {@code @JsonIgnore}, so a genuine bundle carries none and is re-imported into the write tenant
   * of the request. Ignoring them leaves the tenant of every built entity to the importer, and
   * keeps a bundle from creating a tenant or attaching a user to one.
   */
  private static boolean targetsTenant(Field field) {
    if (Tenant.class.isAssignableFrom(field.getType())) {
      return true;
    }
    return field.getGenericType() instanceof ParameterizedType parameterized
        && Arrays.asList(parameterized.getActualTypeArguments()).contains(Tenant.class);
  }

  private T resolveOrBuildEntity(
      ResourceIdentifier resourceIdentifier,
      Map<String, ResourceObject> includedMap,
      Map<String, Pair<T, Boolean>> entityCache,
      List<CanRemapWeakRelationships> entitiesNeedingRemapping,
      IncludeOptions includeOptions,
      boolean ifExistsOnly,
      String writeTenantId,
      ImportTypes types) {
    if (resourceIdentifier == null) {
      return null;
    }

    String id = resourceIdentifier.id();
    String type = resourceIdentifier.type();

    ResourceObject included = includedMap.get(id);
    // A side-loaded resource is built with its own type, which may differ from the reference's.
    String builtType = included != null ? included.type() : type;
    if (!types.allowsRelated(builtType)) {
      log.warn("Skipping resource of type '{}' (id='{}'): outside the import", builtType, id);
      return null;
    }

    // Available in the bundle
    if (included != null) {
      return buildEntity(
          included,
          includedMap,
          entityCache,
          entitiesNeedingRemapping,
          includeOptions,
          false,
          ifExistsOnly,
          writeTenantId,
          types);
    }

    // Not present in the bundle: a reference to a row of the target instance
    Class<T> clazz;
    try {
      clazz = classForTypeOrThrow(type);
    } catch (IllegalArgumentException e) {
      log.warn("Skipping reference to unknown entity type '{}' (id='{}')", type, id);
      return null;
    }
    if (!hasText(id)) {
      return null;
    }
    // A child row belongs to its parent row: it binds only when the bundle includes it.
    if (!isTenantScoped(clazz)) {
      log.warn("Skipping reference to a '{}' resource that is not in the bundle", type);
      return null;
    }
    return existingRowOfWriteTenant(clazz, id, type, ifExistsOnly, writeTenantId);
  }

  /**
   * A row found by its business key belongs to the write tenant. A dual-scope row of the platform
   * (no tenant) is shared and also matches, after the rows of the tenant.
   */
  private static String writeTenantClause(Class<?> clazz) {
    if (TenantBase.class.isAssignableFrom(clazz)) {
      return " AND e.tenant.id = :writeTenantId";
    }
    if (DualScopeBase.class.isAssignableFrom(clazz)) {
      return " AND (e.tenant.id = :writeTenantId OR e.tenant IS NULL)"
          + " ORDER BY CASE WHEN e.tenant IS NULL THEN 1 ELSE 0 END";
    }
    if (TenantIdBase.class.isAssignableFrom(clazz)) {
      return " AND e.tenantId = :writeTenantId";
    }
    return "";
  }

  private static boolean isTenantScoped(Class<?> clazz) {
    return TenantBase.class.isAssignableFrom(clazz) || DualScopeBase.class.isAssignableFrom(clazz);
  }

  /**
   * Binds a tenant-scoped row referenced by id only when it belongs to the write tenant. The id
   * comes from the file, so a guessed or replayed id must not bind a row of another tenant: the
   * lookup runs under the request scope, which hides the other tenants' rows of an active table,
   * and the row's tenant is checked explicitly for the tables the scope does not cover yet. A
   * platform row (no tenant) of a dual-scope table is shared and binds as is. A reference that
   * resolves to nothing refuses the import instead of binding blind, unless the relationship is
   * imported in {@code IF_EXISTS_IN_DB} mode, where the child is skipped like any missing row.
   */
  private T existingRowOfWriteTenant(
      Class<T> clazz, String id, String type, boolean ifExistsOnly, String writeTenantId) {
    T existing = entityManager.find(clazz, id);
    if (existing != null && belongsToWriteTenant(existing, writeTenantId)) {
      return existing;
    }
    if (ifExistsOnly) {
      throw new IllegalArgumentException(
          "Entity of type '"
              + clazz.getSimpleName()
              + "' not found in database, skipped (IF_EXISTS_IN_DB mode)");
    }
    throw new EntityNotFoundException("Referenced " + type + " '" + id + "' not found");
  }

  private static boolean belongsToWriteTenant(Object entity, String writeTenantId) {
    if (entity instanceof DualScopeBase dualScope) {
      Tenant tenant = dualScope.getTenant();
      return tenant == null || tenant.getId() == null || tenant.getId().equals(writeTenantId);
    }
    Tenant tenant = ((TenantBase) entity).getTenant();
    return tenant != null && tenant.getId() != null && tenant.getId().equals(writeTenantId);
  }

  private final Map<String, Class<T>> typeToClassCache = new HashMap<>();

  @SuppressWarnings("unchecked")
  private Class<T> classForTypeOrThrow(String type) {
    if (type == null || type.isBlank()) {
      throw new IllegalArgumentException("Type is required");
    }

    Class<T> cached = typeToClassCache.get(type);
    if (cached != null) {
      return cached;
    }

    for (EntityType<?> et : entityManager.getMetamodel().getEntities()) {
      Class<T> javaType = (Class<T>) et.getJavaType();
      String resolved = resolveType(javaType);
      typeToClassCache.putIfAbsent(resolved, javaType);
    }

    Class<T> found = typeToClassCache.get(type);
    if (found != null) {
      return found;
    }

    throw new IllegalArgumentException("Unknown type: " + type);
  }

  /**
   * Converts a value to the type declared by the given field, preserving generic type parameters
   * (e.g. {@code List<PayloadArgument>}) so that Jackson produces correctly typed objects instead
   * of raw {@code LinkedHashMap} instances.
   */
  private Object safeConvert(Object value, Field field) {
    if (value == null) {
      return null;
    }
    if (field.getType().isInstance(value)
        && !(value instanceof Collection)
        && !(value instanceof Map)) {
      return value;
    }
    com.fasterxml.jackson.databind.JavaType javaType =
        objectMapper.getTypeFactory().constructType(field.getGenericType());
    return objectMapper.convertValue(value, javaType);
  }

  private Object safeConvert(Object value, Class<?> targetType) {
    if (value == null) {
      return null;
    }
    if (targetType.isInstance(value)) {
      return value;
    }
    return objectMapper.convertValue(value, targetType);
  }
}
